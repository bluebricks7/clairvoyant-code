// Tiny JSON-RPC 2.0 server over stdio, enough to be an MCP server for Claude Code.
// MCP's stdio transport is newline-delimited JSON on stdin/stdout. Nothing else may
// be written to stdout, so all logging goes to stderr (see log.mjs).

import { EventEmitter } from 'node:events'

export const SUPPORTED_PROTOCOL_VERSIONS = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05']

export class JsonRpcError extends Error {
  constructor(code, message, data) {
    super(message)
    this.code = code
    this.data = data
  }
}

export class StdioRpcServer extends EventEmitter {
  /**
   * @param {{ input?: NodeJS.ReadableStream, output?: NodeJS.WritableStream }} [streams]
   */
  constructor({ input = process.stdin, output = process.stdout } = {}) {
    super()
    this.input = input
    this.output = output
    this.requestHandlers = new Map()
    this.notificationHandlers = new Map()
    this.buffer = ''
    this.closed = false
  }

  onRequest(method, handler) {
    this.requestHandlers.set(method, handler)
    return this
  }

  onNotification(method, handler) {
    this.notificationHandlers.set(method, handler)
    return this
  }

  start() {
    this.input.setEncoding?.('utf8')
    this.input.on('data', chunk => this._onData(chunk))
    this.input.on('end', () => this._close('stdin ended'))
    this.input.on('close', () => this._close('stdin closed'))
    this.input.on('error', err => this._close(`stdin error: ${err.message}`))
    this.output.on?.('error', err => this._close(`stdout error: ${err.message}`))
    this.input.resume?.()
  }

  notify(method, params) {
    return this._write({ jsonrpc: '2.0', method, ...(params === undefined ? {} : { params }) })
  }

  _close(reason) {
    if (this.closed) return
    this.closed = true
    this.emit('close', reason)
  }

  _write(message) {
    if (this.closed) return false
    try {
      this.output.write(JSON.stringify(message) + '\n')
      return true
    } catch (err) {
      this._close(`write failed: ${err.message}`)
      return false
    }
  }

  _onData(chunk) {
    this.buffer += chunk
    let index
    while ((index = this.buffer.indexOf('\n')) >= 0) {
      const line = this.buffer.slice(0, index).replace(/\r$/, '')
      this.buffer = this.buffer.slice(index + 1)
      if (!line.trim()) continue
      let message
      try {
        message = JSON.parse(line)
      } catch {
        this._write({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } })
        continue
      }
      if (Array.isArray(message)) {
        for (const m of message) this._dispatch(m)
      } else {
        this._dispatch(message)
      }
    }
  }

  async _dispatch(message) {
    if (!message || typeof message !== 'object' || message.jsonrpc !== '2.0') {
      if (message && message.id !== undefined) {
        this._write({ jsonrpc: '2.0', id: message.id ?? null, error: { code: -32600, message: 'Invalid Request' } })
      }
      return
    }
    const isRequest = typeof message.method === 'string' && message.id !== undefined && message.id !== null
    const isNotification = typeof message.method === 'string' && (message.id === undefined || message.id === null)

    if (isNotification) {
      const handler = this.notificationHandlers.get(message.method)
      if (!handler) return
      try {
        await handler(message.params ?? {}, message)
      } catch (err) {
        this.emit('error', err)
      }
      return
    }

    if (isRequest) {
      const handler = this.requestHandlers.get(message.method)
      if (!handler) {
        this._write({ jsonrpc: '2.0', id: message.id, error: { code: -32601, message: `Method not found: ${message.method}` } })
        return
      }
      try {
        const result = await handler(message.params ?? {}, message)
        this._write({ jsonrpc: '2.0', id: message.id, result: result ?? {} })
      } catch (err) {
        const code = err instanceof JsonRpcError ? err.code : -32603
        this._write({
          jsonrpc: '2.0',
          id: message.id,
          error: { code, message: err?.message ?? 'Internal error', ...(err?.data !== undefined ? { data: err.data } : {}) },
        })
      }
      return
    }
    // A response to a request we sent; this server never sends requests.
  }
}

/** Picks the protocol version to answer an initialize request with. */
export function negotiateProtocolVersion(requested) {
  return SUPPORTED_PROTOCOL_VERSIONS.includes(requested) ? requested : SUPPORTED_PROTOCOL_VERSIONS[0]
}
