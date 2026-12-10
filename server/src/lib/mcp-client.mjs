// Small MCP client used by gateway mode to call your MCP servers' tools.
// Supports local stdio servers (command + args) and remote Streamable HTTP servers (url).

import { spawn } from 'node:child_process'
import { VERSION } from '../config.mjs'

const CLIENT_INFO = { name: 'visionclaude-gateway', version: VERSION }
const PROTOCOL_VERSION = '2025-06-18'

/** Quotes one argument for cmd.exe when a Windows command must run through the shell. */
function winQuote(arg) {
  const s = String(arg)
  if (s && !/[\s"&|<>^()%!]/.test(s)) return s
  return `"${s.replace(/(\\*)"/g, '$1$1\\"').replace(/(\\*)$/, '$1$1')}"`
}

class BaseClient {
  constructor(name) {
    this.name = name
    this.nextId = 1
    this.pending = new Map()
    this.serverInfo = null
  }

  async initialize() {
    const result = await this.request('initialize', {
      protocolVersion: PROTOCOL_VERSION,
      capabilities: {},
      clientInfo: CLIENT_INFO,
    })
    this.serverInfo = result?.serverInfo ?? null
    this.protocolVersion = result?.protocolVersion ?? PROTOCOL_VERSION
    await this.notify('notifications/initialized')
    return result
  }

  async listTools() {
    const tools = []
    let cursor
    for (let page = 0; page < 20; page++) {
      const result = await this.request('tools/list', cursor ? { cursor } : {})
      tools.push(...(result?.tools ?? []))
      cursor = result?.nextCursor
      if (!cursor) break
    }
    return tools
  }

  callTool(name, args, timeoutMs = 120000) {
    return this.request('tools/call', { name, arguments: args ?? {} }, timeoutMs)
  }

  _settle(message) {
    const pending = this.pending.get(message.id)
    if (!pending) return
    this.pending.delete(message.id)
    clearTimeout(pending.timer)
    if (message.error) pending.reject(new Error(`${this.name}: ${message.error.message ?? 'error'}`))
    else pending.resolve(message.result)
  }

  _failAll(err) {
    for (const p of this.pending.values()) {
      clearTimeout(p.timer)
      p.reject(err)
    }
    this.pending.clear()
  }

  /** Answers requests the server sends to us; we support none except ping. */
  _serverRequest(message) {
    if (message.method === 'ping') return { jsonrpc: '2.0', id: message.id, result: {} }
    return { jsonrpc: '2.0', id: message.id, error: { code: -32601, message: 'Method not supported by VisionClaude gateway' } }
  }
}

export class McpStdioClient extends BaseClient {
  constructor(name, { command, args = [], env = {}, cwd }) {
    super(name)
    this.command = command
    this.args = args
    this.env = env
    this.cwd = cwd
    this.buffer = ''
  }

  async connect() {
    const isWin = process.platform === 'win32'
    const env = { ...process.env, ...this.env }
    this.child = isWin
      ? spawn([this.command, ...this.args].map(winQuote).join(' '), { shell: true, env, cwd: this.cwd, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] })
      : spawn(this.command, this.args, { env, cwd: this.cwd, stdio: ['pipe', 'pipe', 'pipe'] })
    this.child.stdout.setEncoding('utf8')
    this.child.stdout.on('data', chunk => this._onData(chunk))
    this.child.stderr.on('data', () => {}) // servers log here; ignore
    this.child.on('error', err => this._failAll(new Error(`${this.name}: ${err.message}`)))
    this.child.on('exit', code => this._failAll(new Error(`${this.name} exited (${code})`)))
    await this.initialize()
    return this
  }

  _onData(chunk) {
    this.buffer += chunk
    let i
    while ((i = this.buffer.indexOf('\n')) >= 0) {
      const line = this.buffer.slice(0, i).trim()
      this.buffer = this.buffer.slice(i + 1)
      if (!line) continue
      let message
      try {
        message = JSON.parse(line)
      } catch {
        continue
      }
      if (message.method && message.id !== undefined) this._writeLine(this._serverRequest(message))
      else if (message.id !== undefined) this._settle(message)
    }
  }

  _writeLine(message) {
    this.child?.stdin.write(JSON.stringify(message) + '\n')
  }

  request(method, params, timeoutMs = 60000) {
    const id = this.nextId++
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id)
        reject(new Error(`${this.name}: ${method} timed out`))
      }, timeoutMs)
      this.pending.set(id, { resolve, reject, timer })
      this._writeLine({ jsonrpc: '2.0', id, method, ...(params ? { params } : {}) })
    })
  }

  async notify(method, params) {
    this._writeLine({ jsonrpc: '2.0', method, ...(params ? { params } : {}) })
  }

  close() {
    try {
      this.child?.stdin.end()
      this.child?.kill()
    } catch {
      /* already gone */
    }
  }
}

/** Parses an SSE body and returns the JSON-RPC messages it carries. */
function parseSse(text) {
  const out = []
  for (const block of text.split(/\r?\n\r?\n/)) {
    const data = block
      .split(/\r?\n/)
      .filter(l => l.startsWith('data:'))
      .map(l => l.slice(5).replace(/^ /, ''))
      .join('\n')
    if (!data) continue
    try {
      out.push(JSON.parse(data))
    } catch {
      /* ignore */
    }
  }
  return out
}

export class McpHttpClient extends BaseClient {
  constructor(name, { url, headers = {} }) {
    super(name)
    this.url = url
    this.headers = headers
    this.sessionId = null
  }

  async connect() {
    await this.initialize()
    return this
  }

  async _post(message, timeoutMs) {
    const res = await fetch(this.url, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        accept: 'application/json, text/event-stream',
        ...(this.protocolVersion ? { 'mcp-protocol-version': this.protocolVersion } : {}),
        ...(this.sessionId ? { 'mcp-session-id': this.sessionId } : {}),
        ...this.headers,
      },
      body: JSON.stringify(message),
      signal: AbortSignal.timeout(timeoutMs),
    })
    const sid = res.headers.get('mcp-session-id')
    if (sid) this.sessionId = sid
    if (!res.ok && res.status !== 202) {
      throw new Error(`${this.name}: HTTP ${res.status} ${(await res.text().catch(() => '')).slice(0, 200)}`)
    }
    if (res.status === 202 || message.id === undefined) return []
    const type = res.headers.get('content-type') ?? ''
    const text = await res.text()
    if (type.includes('text/event-stream')) return parseSse(text)
    if (!text.trim()) return []
    const parsed = JSON.parse(text)
    return Array.isArray(parsed) ? parsed : [parsed]
  }

  async request(method, params, timeoutMs = 60000) {
    const id = this.nextId++
    const messages = await this._post({ jsonrpc: '2.0', id, method, ...(params ? { params } : {}) }, timeoutMs)
    const reply = messages.find(m => m.id === id && (m.result !== undefined || m.error))
    if (!reply) throw new Error(`${this.name}: no response to ${method}`)
    if (reply.error) throw new Error(`${this.name}: ${reply.error.message ?? 'error'}`)
    return reply.result
  }

  async notify(method, params) {
    await this._post({ jsonrpc: '2.0', method, ...(params ? { params } : {}) }, 15000).catch(() => {})
  }

  close() {
    if (!this.sessionId) return
    fetch(this.url, { method: 'DELETE', headers: { 'mcp-session-id': this.sessionId, ...this.headers } }).catch(() => {})
  }
}

/** Creates and connects a client from a Claude Desktop-style server entry. */
export async function connectServer(name, config) {
  const client = config.url
    ? new McpHttpClient(name, { url: config.url, headers: config.headers ?? {} })
    : new McpStdioClient(name, { command: config.command, args: config.args ?? [], env: config.env ?? {}, cwd: config.cwd })
  if (!config.url && !config.command) throw new Error(`${name}: needs "command" or "url"`)
  await client.connect()
  return client
}
