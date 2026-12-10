import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { createServer } from 'node:http'
import { connect } from 'node:net'
import { after, before, describe, it } from 'node:test'
import { acceptKey, acceptUpgrade } from '../src/lib/websocket.mjs'
import { waitFor } from './helpers.mjs'

const hasClient = typeof WebSocket === 'function'

describe('websocket server', () => {
  let server
  let port
  const connections = []

  before(async () => {
    server = createServer((_req, res) => res.end('ok'))
    server.on('upgrade', (req, socket, head) => {
      const ws = acceptUpgrade(req, socket, head, { maxPayload: 4 * 1024 * 1024 })
      if (!ws) return
      connections.push(ws)
      ws.on('message', (data, isBinary) => {
        if (!isBinary && data === 'close-me') return ws.close(4000, 'bye')
        ws.send(isBinary ? data : `echo:${data}`)
      })
      ws.on('error', () => {})
    })
    await new Promise(r => server.listen(0, '127.0.0.1', r))
    port = server.address().port
  })

  after(() => server.close())

  it('computes the RFC 6455 accept key', () => {
    assert.equal(acceptKey('dGhlIHNhbXBsZSBub25jZQ=='), 's3pPLMBiTxaQ9kYGzzhZRbK+xOo=')
  })

  it('echoes text, unicode, large and binary messages', { skip: !hasClient }, async () => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/`)
    ws.binaryType = 'arraybuffer'
    const got = []
    ws.addEventListener('message', e => got.push(e.data))
    await new Promise(r => ws.addEventListener('open', r, { once: true }))
    const big = 'x'.repeat(1_500_000)
    ws.send('hello')
    ws.send('héllo — 👓')
    ws.send(big)
    ws.send(new Uint8Array([1, 2, 3, 250]))
    await waitFor(() => got.length === 4, 5000, 'echoes')
    assert.equal(got[0], 'echo:hello')
    assert.equal(got[1], 'echo:héllo — 👓')
    assert.equal(got[2].length, big.length + 5)
    assert.deepEqual([...new Uint8Array(got[3])], [1, 2, 3, 250])
    ws.close()
  })

  it('completes a server-initiated close with the code', { skip: !hasClient }, async () => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/`)
    await new Promise(r => ws.addEventListener('open', r, { once: true }))
    const closed = new Promise(r => ws.addEventListener('close', e => r(e), { once: true }))
    ws.send('close-me')
    const ev = await closed
    assert.equal(ev.code, 4000)
    assert.equal(ev.reason, 'bye')
  })

  function rawClient() {
    return new Promise(resolve => {
      const sock = connect(port, '127.0.0.1', () => {
        const key = randomBytes(16).toString('base64')
        sock.write(
          `GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: ${key}\r\nSec-WebSocket-Version: 13\r\n\r\n`,
        )
      })
      let data = Buffer.alloc(0)
      let upgraded = false
      const frames = []
      sock.on('data', chunk => {
        data = Buffer.concat([data, chunk])
        if (!upgraded) {
          const i = data.indexOf('\r\n\r\n')
          if (i < 0) return
          assert.match(data.subarray(0, i).toString(), /101 Switching Protocols/)
          upgraded = true
          data = data.subarray(i + 4)
          resolve({ sock, frames })
        }
        // parse unmasked server frames (small ones only in these tests)
        while (data.length >= 2) {
          let len = data[1] & 0x7f
          let off = 2
          if (len === 126) {
            if (data.length < 4) break
            len = data.readUInt16BE(2)
            off = 4
          }
          if (data.length < off + len) break
          frames.push({ opcode: data[0] & 0x0f, fin: (data[0] & 0x80) !== 0, payload: data.subarray(off, off + len) })
          data = data.subarray(off + len)
        }
      })
    })
  }

  function maskedFrame(opcode, payload, fin = true) {
    const mask = randomBytes(4)
    const body = Buffer.from(payload)
    for (let i = 0; i < body.length; i++) body[i] ^= mask[i & 3]
    const head = body.length < 126 ? Buffer.from([(fin ? 0x80 : 0) | opcode, 0x80 | body.length]) : Buffer.from([(fin ? 0x80 : 0) | opcode, 0x80 | 126, body.length >> 8, body.length & 0xff])
    return Buffer.concat([head, mask, body])
  }

  it('reassembles fragmented messages and answers pings', async () => {
    const { sock, frames } = await rawClient()
    sock.write(maskedFrame(0x1, 'frag', false))
    sock.write(maskedFrame(0x9, 'are-you-there')) // ping between fragments
    sock.write(maskedFrame(0x0, 'mented', true))
    await waitFor(() => frames.length >= 2, 3000, 'frames')
    const pong = frames.find(f => f.opcode === 0xa)
    const text = frames.find(f => f.opcode === 0x1)
    assert.equal(pong.payload.toString(), 'are-you-there')
    assert.equal(text.payload.toString(), 'echo:fragmented')
    sock.destroy()
  })

  it('rejects unmasked client frames with 1002', async () => {
    const { sock, frames } = await rawClient()
    sock.write(Buffer.concat([Buffer.from([0x81, 0x02]), Buffer.from('hi')]))
    await waitFor(() => frames.find(f => f.opcode === 0x8), 3000, 'close frame')
    assert.equal(frames.find(f => f.opcode === 0x8).payload.readUInt16BE(0), 1002)
    sock.destroy()
  })

  it('rejects invalid UTF-8 with 1007', async () => {
    const { sock, frames } = await rawClient()
    sock.write(maskedFrame(0x1, Buffer.from([0xc3, 0x28])))
    await waitFor(() => frames.find(f => f.opcode === 0x8), 3000, 'close frame')
    assert.equal(frames.find(f => f.opcode === 0x8).payload.readUInt16BE(0), 1007)
    sock.destroy()
  })

  it('rejects oversized messages with 1009', async () => {
    const { sock, frames } = await rawClient()
    // Claims 8 MB in the 64-bit length field; the limit is 4 MB.
    const head = Buffer.alloc(10)
    head[0] = 0x81
    head[1] = 0x80 | 127
    head.writeBigUInt64BE(8n * 1024n * 1024n, 2)
    sock.write(Buffer.concat([head, randomBytes(4)]))
    await waitFor(() => frames.find(f => f.opcode === 0x8), 3000, 'close frame')
    assert.equal(frames.find(f => f.opcode === 0x8).payload.readUInt16BE(0), 1009)
    sock.destroy()
  })

  it('answers a wrong protocol version with 426', async () => {
    const reply = await new Promise(resolve => {
      const sock = connect(port, '127.0.0.1', () => {
        sock.write(
          'GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n' +
            `Sec-WebSocket-Key: ${randomBytes(16).toString('base64')}\r\nSec-WebSocket-Version: 8\r\n\r\n`,
        )
      })
      let text = ''
      sock.on('data', c => (text += c))
      sock.on('close', () => resolve(text))
    })
    assert.match(reply, /^HTTP\/1\.1 426/)
    assert.match(reply, /Sec-WebSocket-Version: 13/)
  })
})
