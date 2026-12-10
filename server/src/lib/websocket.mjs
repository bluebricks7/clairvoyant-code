// Minimal, dependency-free WebSocket server (RFC 6455) for Node.js.
//
// Covers what the phone link needs: the HTTP upgrade handshake, masked client
// frames, fragmentation, ping/pong, close handshake, UTF-8 validation and a
// payload limit. No extensions (permessage-deflate) are negotiated, so clients
// must send uncompressed frames, which every compliant client does by default.

import { createHash } from 'node:crypto'
import { EventEmitter } from 'node:events'

const GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11'
const EMPTY = Buffer.alloc(0)

export const OPCODE = Object.freeze({
  CONTINUATION: 0x0,
  TEXT: 0x1,
  BINARY: 0x2,
  CLOSE: 0x8,
  PING: 0x9,
  PONG: 0xa,
})

export const READY_STATE = Object.freeze({ CONNECTING: 0, OPEN: 1, CLOSING: 2, CLOSED: 3 })

/** Computes the Sec-WebSocket-Accept value for a client key. */
export function acceptKey(key) {
  return createHash('sha1').update(key + GUID).digest('base64')
}

function isValidCloseCode(code) {
  return (
    (code >= 1000 && code <= 1014 && code !== 1004 && code !== 1005 && code !== 1006) ||
    (code >= 3000 && code <= 4999)
  )
}

function headerList(value) {
  return String(value ?? '')
    .split(',')
    .map(s => s.trim().toLowerCase())
    .filter(Boolean)
}

/** Builds a server-to-client frame (servers never mask). Returns [header, payload]. */
export function encodeFrame(opcode, payload, fin = true) {
  const len = payload.length
  let header
  if (len < 126) {
    header = Buffer.allocUnsafe(2)
    header[1] = len
  } else if (len < 65536) {
    header = Buffer.allocUnsafe(4)
    header[1] = 126
    header.writeUInt16BE(len, 2)
  } else {
    header = Buffer.allocUnsafe(10)
    header[1] = 127
    header.writeBigUInt64BE(BigInt(len), 2)
  }
  header[0] = (fin ? 0x80 : 0) | opcode
  return [header, payload]
}

export class WebSocketConnection extends EventEmitter {
  /**
   * @param {import('node:net').Socket} socket
   * @param {{ maxPayload?: number, head?: Buffer }} [options]
   */
  constructor(socket, options = {}) {
    super()
    this.socket = socket
    this.maxPayload = options.maxPayload ?? 32 * 1024 * 1024
    this.readyState = READY_STATE.OPEN
    this.isAlive = true

    this._chunks = []
    this._buffered = 0
    this._state = 'info'
    this._fin = false
    this._opcode = 0
    this._masked = false
    this._payloadLength = 0
    this._mask = null
    this._fragments = []
    this._fragmentsLength = 0
    this._fragmentOpcode = 0
    this._closeSent = false
    this._closeCode = 1006
    this._closeReason = ''
    this._decoder = new TextDecoder('utf-8', { fatal: true })

    socket.setNoDelay(true)
    socket.setTimeout(0)
    socket.on('data', chunk => this._onData(chunk))
    socket.on('error', err => this.emit('error', err))
    socket.on('close', () => this._onSocketClose())
    socket.on('end', () => {
      if (this.readyState === READY_STATE.OPEN) this._closeCode = 1006
      socket.end()
    })

    if (options.head && options.head.length) this._onData(options.head)
  }

  /** Sends a string as a text frame, or a Buffer/Uint8Array as a binary frame. */
  send(data) {
    if (this.readyState !== READY_STATE.OPEN) return false
    if (typeof data === 'string') return this._write(OPCODE.TEXT, Buffer.from(data, 'utf8'))
    return this._write(OPCODE.BINARY, Buffer.isBuffer(data) ? data : Buffer.from(data))
  }

  ping(data = EMPTY) {
    if (this.readyState !== READY_STATE.OPEN) return false
    return this._write(OPCODE.PING, Buffer.from(data).subarray(0, 125))
  }

  /** Starts the closing handshake. */
  close(code = 1000, reason = '') {
    if (this.readyState === READY_STATE.CLOSED) return
    if (this.readyState === READY_STATE.OPEN) {
      this.readyState = READY_STATE.CLOSING
      this._closeCode = code
      this._closeReason = reason
      this._sendClose(code, reason)
      // Do not wait forever for the peer to answer.
      this._closeTimer = setTimeout(() => this.terminate(), 3000)
      this._closeTimer.unref?.()
    }
  }

  /** Destroys the connection immediately. */
  terminate() {
    if (this.readyState === READY_STATE.CLOSED) return
    this.socket.destroy()
  }

  get bufferedAmount() {
    return this.socket.writableLength
  }

  _write(opcode, payload) {
    const [header, body] = encodeFrame(opcode, payload)
    this.socket.cork()
    this.socket.write(header)
    const ok = body.length ? this.socket.write(body) : true
    this.socket.uncork()
    return ok
  }

  _sendClose(code, reason) {
    if (this._closeSent) return
    this._closeSent = true
    let payload = EMPTY
    if (code !== undefined && code !== 1005) {
      const reasonBuf = Buffer.from(String(reason ?? ''), 'utf8').subarray(0, 123)
      payload = Buffer.allocUnsafe(2 + reasonBuf.length)
      payload.writeUInt16BE(code, 0)
      reasonBuf.copy(payload, 2)
    }
    try {
      this._write(OPCODE.CLOSE, payload)
    } catch {
      /* socket already gone */
    }
  }

  _fail(code, reason) {
    // Protocol error: tell the peer why, then drop the connection.
    if (this.readyState === READY_STATE.OPEN) {
      this.readyState = READY_STATE.CLOSING
      this._closeCode = code
      this._closeReason = reason
      this._sendClose(code, reason)
    }
    this._state = 'failed'
    this.socket.end()
    setTimeout(() => this.socket.destroy(), 1000).unref?.()
  }

  _onSocketClose() {
    clearTimeout(this._closeTimer)
    if (this.readyState === READY_STATE.CLOSED) return
    this.readyState = READY_STATE.CLOSED
    this._chunks = []
    this._fragments = []
    this.emit('close', this._closeCode, this._closeReason)
  }

  _consume(n) {
    if (n === 0) return EMPTY
    this._buffered -= n
    const first = this._chunks[0]
    if (first.length === n) return this._chunks.shift()
    if (first.length > n) {
      this._chunks[0] = first.subarray(n)
      return first.subarray(0, n)
    }
    const out = Buffer.allocUnsafe(n)
    let offset = 0
    while (offset < n) {
      const chunk = this._chunks[0]
      const take = Math.min(chunk.length, n - offset)
      chunk.copy(out, offset, 0, take)
      offset += take
      if (take === chunk.length) this._chunks.shift()
      else this._chunks[0] = chunk.subarray(take)
    }
    return out
  }

  _onData(chunk) {
    if (this._state === 'failed') return
    this._chunks.push(chunk)
    this._buffered += chunk.length
    try {
      this._parse()
    } catch (err) {
      this.emit('error', err)
      this._fail(1011, 'internal error')
    }
  }

  _parse() {
    for (;;) {
      switch (this._state) {
        case 'info': {
          if (this._buffered < 2) return
          const b = this._consume(2)
          this._fin = (b[0] & 0x80) !== 0
          const rsv = b[0] & 0x70
          this._opcode = b[0] & 0x0f
          this._masked = (b[1] & 0x80) !== 0
          this._payloadLength = b[1] & 0x7f
          if (rsv !== 0) return this._fail(1002, 'RSV bits must be clear')
          if (!this._masked) return this._fail(1002, 'client frames must be masked')
          const isControl = this._opcode >= 0x8
          if (isControl) {
            if (!this._fin) return this._fail(1002, 'fragmented control frame')
            if (this._payloadLength > 125) return this._fail(1002, 'control frame too large')
            if (![OPCODE.CLOSE, OPCODE.PING, OPCODE.PONG].includes(this._opcode)) {
              return this._fail(1002, 'unknown control opcode')
            }
          } else if (this._opcode === OPCODE.CONTINUATION) {
            if (!this._fragmentOpcode) return this._fail(1002, 'unexpected continuation frame')
          } else if (this._opcode === OPCODE.TEXT || this._opcode === OPCODE.BINARY) {
            if (this._fragmentOpcode) return this._fail(1002, 'expected continuation frame')
          } else {
            return this._fail(1002, 'unknown opcode')
          }
          this._state = this._payloadLength === 126 ? 'len16' : this._payloadLength === 127 ? 'len64' : 'mask'
          break
        }
        case 'len16': {
          if (this._buffered < 2) return
          this._payloadLength = this._consume(2).readUInt16BE(0)
          this._state = 'mask'
          break
        }
        case 'len64': {
          if (this._buffered < 8) return
          const big = this._consume(8).readBigUInt64BE(0)
          if (big > BigInt(Number.MAX_SAFE_INTEGER)) return this._fail(1009, 'frame too large')
          this._payloadLength = Number(big)
          this._state = 'mask'
          break
        }
        case 'mask': {
          if (this._buffered < 4) return
          this._mask = this._consume(4)
          const total = this._opcode >= 0x8 ? this._payloadLength : this._fragmentsLength + this._payloadLength
          if (total > this.maxPayload) return this._fail(1009, 'message too large')
          this._state = 'data'
          break
        }
        case 'data': {
          if (this._buffered < this._payloadLength) return
          const data = this._consume(this._payloadLength)
          // Copy before unmasking: the slice may share memory with a reused chunk.
          const payload = Buffer.from(data)
          const mask = this._mask
          for (let i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3]
          this._state = 'info'
          this._handleFrame(payload)
          if (this._state === 'failed') return
          break
        }
        default:
          return
      }
    }
  }

  _handleFrame(payload) {
    const opcode = this._opcode
    if (opcode === OPCODE.PING) {
      this.isAlive = true
      if (this.readyState === READY_STATE.OPEN) this._write(OPCODE.PONG, payload)
      this.emit('ping', payload)
      return
    }
    if (opcode === OPCODE.PONG) {
      this.isAlive = true
      this.emit('pong', payload)
      return
    }
    if (opcode === OPCODE.CLOSE) {
      let code = 1005
      let reason = ''
      if (payload.length === 1) return this._fail(1002, 'invalid close payload')
      if (payload.length >= 2) {
        code = payload.readUInt16BE(0)
        if (!isValidCloseCode(code)) return this._fail(1002, 'invalid close code')
        try {
          reason = this._decoder.decode(payload.subarray(2))
        } catch {
          return this._fail(1007, 'invalid UTF-8 in close reason')
        }
      }
      this._closeCode = code
      this._closeReason = reason
      if (this.readyState === READY_STATE.OPEN) {
        this.readyState = READY_STATE.CLOSING
        this._sendClose(code === 1005 ? 1000 : code, '')
      }
      this.socket.end()
      return
    }

    // Data frames.
    this.isAlive = true
    if (opcode !== OPCODE.CONTINUATION) this._fragmentOpcode = opcode
    this._fragments.push(payload)
    this._fragmentsLength += payload.length
    if (!this._fin) return

    const messageOpcode = this._fragmentOpcode
    const message = this._fragments.length === 1 ? this._fragments[0] : Buffer.concat(this._fragments, this._fragmentsLength)
    this._fragments = []
    this._fragmentsLength = 0
    this._fragmentOpcode = 0

    if (this.readyState !== READY_STATE.OPEN) return
    if (messageOpcode === OPCODE.TEXT) {
      let text
      try {
        text = this._decoder.decode(message)
      } catch {
        return this._fail(1007, 'invalid UTF-8')
      }
      this.emit('message', text, false)
    } else {
      this.emit('message', message, true)
    }
  }
}

/**
 * Completes a WebSocket upgrade on an HTTP 'upgrade' event.
 * Returns the connection, or null after answering the request with an error.
 *
 * @param {import('node:http').IncomingMessage} req
 * @param {import('node:net').Socket} socket
 * @param {Buffer} head
 * @param {{ maxPayload?: number }} [options]
 */
export function acceptUpgrade(req, socket, head, options = {}) {
  const reject = (status, text, extraHeaders = '') => {
    socket.end(
      `HTTP/1.1 ${status} ${text}\r\nConnection: close\r\nContent-Type: text/plain\r\n${extraHeaders}Content-Length: ${Buffer.byteLength(text)}\r\n\r\n${text}`,
    )
    return null
  }
  if (req.method !== 'GET') return reject(405, 'Method Not Allowed')
  if (!headerList(req.headers.upgrade).includes('websocket')) return reject(400, 'Bad Request')
  if (!headerList(req.headers.connection).includes('upgrade')) return reject(400, 'Bad Request')
  if (req.headers['sec-websocket-version'] !== '13') {
    return reject(426, 'Upgrade Required', 'Sec-WebSocket-Version: 13\r\n')
  }
  const key = req.headers['sec-websocket-key']
  if (typeof key !== 'string' || Buffer.from(key, 'base64').length !== 16) return reject(400, 'Bad Request')

  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      `Sec-WebSocket-Accept: ${acceptKey(key)}\r\n\r\n`,
  )
  return new WebSocketConnection(socket, { maxPayload: options.maxPayload, head })
}

/**
 * Pings every connection on an interval and drops the ones that stop answering.
 * @param {() => Iterable<WebSocketConnection>} getConnections
 */
export function startHeartbeat(getConnections, intervalMs = 25000) {
  const timer = setInterval(() => {
    for (const ws of getConnections()) {
      if (!ws.isAlive) {
        ws.terminate()
        continue
      }
      ws.isAlive = false
      ws.ping()
    }
  }, intervalMs)
  timer.unref?.()
  return () => clearInterval(timer)
}
