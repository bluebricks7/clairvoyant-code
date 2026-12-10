// Shared helpers for the tests (this file has no tests of its own).

import { spawn } from 'node:child_process'
import { mkdtempSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

export const SERVER_DIR = join(dirname(fileURLToPath(import.meta.url)), '..')

export function freePort() {
  return new Promise((resolve, reject) => {
    const srv = createServer()
    srv.once('error', reject)
    srv.listen(0, '127.0.0.1', () => {
      const { port } = srv.address()
      srv.close(() => resolve(port))
    })
  })
}

export function tempHome() {
  return mkdtempSync(join(tmpdir(), 'visionclaude-test-'))
}

/** A fake JPEG: correct magic bytes, which is all the server checks. */
export function fakeJpeg(size = 2048) {
  const buf = Buffer.alloc(size, 0x42)
  buf[0] = 0xff
  buf[1] = 0xd8
  buf[2] = 0xff
  buf[3] = 0xe0
  return buf
}

export function waitFor(predicate, timeoutMs = 5000, label = 'condition') {
  return new Promise((resolve, reject) => {
    const started = Date.now()
    const tick = () => {
      let value
      try {
        value = predicate()
      } catch (err) {
        return reject(err)
      }
      if (value) return resolve(value)
      if (Date.now() - started > timeoutMs) return reject(new Error(`timed out waiting for ${label}`))
      setTimeout(tick, 20)
    }
    tick()
  })
}

/** Spawns a Node script and talks JSON-RPC to it over stdio, like Claude Code does. */
export class StdioPeer {
  constructor(script, env) {
    this.child = spawn(process.execPath, [script], { env: { ...process.env, ...env }, stdio: ['pipe', 'pipe', 'pipe'] })
    this.messages = []
    this.stderr = ''
    this.nextId = 1
    let buf = ''
    this.child.stdout.setEncoding('utf8')
    this.child.stdout.on('data', chunk => {
      buf += chunk
      let i
      while ((i = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, i)
        buf = buf.slice(i + 1)
        if (line.trim()) this.messages.push(JSON.parse(line))
      }
    })
    this.child.stderr.setEncoding('utf8')
    this.child.stderr.on('data', chunk => (this.stderr += chunk))
  }

  send(message) {
    this.child.stdin.write(JSON.stringify(message) + '\n')
  }

  async request(method, params, timeoutMs = 5000) {
    const id = this.nextId++
    this.send({ jsonrpc: '2.0', id, method, params })
    const reply = await waitFor(() => this.messages.find(m => m.id === id), timeoutMs, `${method} response`)
    if (reply.error) throw Object.assign(new Error(reply.error.message), { code: reply.error.code })
    return reply.result
  }

  notify(method, params) {
    this.send({ jsonrpc: '2.0', method, params })
  }

  notification(method, predicate = () => true, timeoutMs = 5000) {
    return waitFor(() => this.messages.find(m => m.method === method && !m.id && predicate(m.params)), timeoutMs, method)
  }

  async stop() {
    this.child.stdin.end()
    await new Promise(resolve => {
      const t = setTimeout(() => {
        this.child.kill()
        resolve()
      }, 3000)
      this.child.once('exit', () => {
        clearTimeout(t)
        resolve()
      })
    })
  }
}

/** A WebSocket "phone" built on the global WebSocket client (Node 22+). */
export async function connectPhone(url, hello) {
  const ws = new WebSocket(url)
  const received = []
  ws.addEventListener('message', e => received.push(JSON.parse(e.data)))
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true })
    ws.addEventListener('error', () => reject(new Error('websocket error')), { once: true })
  })
  if (hello) ws.send(JSON.stringify({ type: 'hello', ...hello }))
  return {
    ws,
    received,
    send: obj => ws.send(JSON.stringify(obj)),
    next: (type, predicate = () => true, timeoutMs = 5000) =>
      waitFor(() => received.find(m => m.type === type && predicate(m)), timeoutMs, `phone message ${type}`),
    close: () => ws.close(),
  }
}
