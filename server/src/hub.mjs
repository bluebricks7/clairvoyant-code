// PhoneHub: the HTTP + WebSocket side of VisionClaude.
//
// Phones (the Android app, or the original iOS app) connect here over the LAN.
// The hub saves camera frames, hands messages to whichever "brain" is running
// (Claude Code channel, standalone gateway, or echo test), and sends replies,
// spoken audio, notices and permission prompts back to the phone.

import { randomBytes, timingSafeEqual } from 'node:crypto'
import { copyFileSync, createReadStream, existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { hostname as osHostname } from 'node:os'
import { basename, extname, join } from 'node:path'
import {
  INBOX_DIR,
  OUTBOX_DIR,
  PUBLIC_DIR,
  VERSION,
  generateToken,
  loadSettings,
  saveSettings,
  saveToken,
  updateEnvFile,
} from './config.mjs'
import { log, preview } from './log.mjs'
import { candidateAddresses, isLoopbackAddress, isWsl } from './lib/net.mjs'
import { qrSvg } from './lib/qrcode.mjs'
import { ElevenLabsTts } from './lib/tts.mjs'
import { acceptUpgrade, READY_STATE, startHeartbeat } from './lib/websocket.mjs'

const MAX_BODY = 40 * 1024 * 1024
const MAX_IMAGE = 25 * 1024 * 1024
const PERMISSION_REPLY_RE = /^\s*(y|yes|n|no)\s+([a-km-z]{5})\s*$/i
const MIME = {
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.png': 'image/png',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
  '.heic': 'image/heic',
  '.mp3': 'audio/mpeg',
  '.wav': 'audio/wav',
  '.mp4': 'video/mp4',
  '.pdf': 'application/pdf',
  '.txt': 'text/plain; charset=utf-8',
  '.md': 'text/markdown; charset=utf-8',
  '.json': 'application/json',
  '.csv': 'text/csv; charset=utf-8',
}

let seq = 0
export function nextId(prefix = 'vc') {
  return `${prefix}${Date.now().toString(36)}${(++seq).toString(36)}`
}

/** Detects the image type from its first bytes. */
export function sniffImage(buf) {
  if (buf.length >= 3 && buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) return { ext: '.jpg', mime: 'image/jpeg' }
  if (buf.length >= 8 && buf.readUInt32BE(0) === 0x89504e47) return { ext: '.png', mime: 'image/png' }
  if (buf.length >= 12 && buf.toString('ascii', 0, 4) === 'RIFF' && buf.toString('ascii', 8, 12) === 'WEBP') return { ext: '.webp', mime: 'image/webp' }
  if (buf.length >= 6 && buf.toString('ascii', 0, 3) === 'GIF') return { ext: '.gif', mime: 'image/gif' }
  if (buf.length >= 12 && buf.toString('ascii', 4, 8) === 'ftyp' && /hei|mif|avi/.test(buf.toString('ascii', 8, 12))) return { ext: '.heic', mime: 'image/heic' }
  return null
}

function safeEqual(a, b) {
  const x = Buffer.from(String(a ?? ''))
  const y = Buffer.from(String(b ?? ''))
  return x.length === y.length && timingSafeEqual(x, y)
}

function sendJson(res, status, body, extraHeaders = {}) {
  const data = JSON.stringify(body)
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store', ...extraHeaders })
  res.end(data)
}

function readBody(req, limit = MAX_BODY) {
  return new Promise((resolve, reject) => {
    const chunks = []
    let size = 0
    req.on('data', chunk => {
      size += chunk.length
      if (size > limit) {
        reject(Object.assign(new Error('payload too large'), { status: 413 }))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => resolve(Buffer.concat(chunks)))
    req.on('error', reject)
  })
}

async function readJson(req, limit) {
  const raw = await readBody(req, limit)
  if (!raw.length) return {}
  try {
    return JSON.parse(raw.toString('utf8'))
  } catch {
    throw Object.assign(new Error('invalid JSON'), { status: 400 })
  }
}

function cleanSource(value, fallback = 'android') {
  const s = String(value ?? fallback).toLowerCase().replace(/[^a-z0-9_-]/g, '').slice(0, 24)
  return s || fallback
}

export class PhoneHub {
  /**
   * @param {{
   *   mode: 'channel'|'gateway'|'echo',
   *   port: number,
   *   bind?: string,
   *   token: string,
   *   onMessage: (msg: object) => Promise<{ delivered: boolean, error?: string }>,
   *   onPermissionVerdict?: (requestId: string, behavior: 'allow'|'deny', by: string) => Promise<boolean>|boolean,
   *   claudeStatus?: () => object,
   *   relayPermissions?: boolean,
   * }} options
   */
  constructor(options) {
    this.mode = options.mode
    this.port = options.port
    this.bind = options.bind ?? '0.0.0.0'
    this.token = options.token
    this.onMessage = options.onMessage
    this.onPermissionVerdict = options.onPermissionVerdict
    this.claudeStatus = options.claudeStatus ?? (() => ({ connected: false }))
    this.relayPermissions = options.relayPermissions ?? false
    this.chatHandler = null // set by gateway mode for the legacy POST /chat endpoint
    this.tts = new ElevenLabsTts()
    this.clients = new Set()
    this.pendingPermissions = new Map()
    this.pendingCaptures = new Map()
    this.activity = []
    this.sseClients = new Set()
    this.startedAt = Date.now()
    this.listening = false
    this.listenError = null
    this._stateTimer = null
  }

  // ── lifecycle ────────────────────────────────────────────────────────────

  start() {
    mkdirSync(INBOX_DIR, { recursive: true })
    mkdirSync(OUTBOX_DIR, { recursive: true })
    this.server = createServer((req, res) => {
      this._route(req, res).catch(err => {
        const status = err?.status ?? 500
        if (status >= 500) log('HTTP error:', err)
        if (!res.headersSent) sendJson(res, status, { error: err?.message ?? 'error' })
        else res.end()
      })
    })
    this.server.on('upgrade', (req, socket, head) => this._upgrade(req, socket, head))
    this.server.on('clientError', (_err, socket) => socket.destroy())
    this.stopHeartbeat = startHeartbeat(() => [...this.clients].map(c => c.ws))
    return new Promise(resolve => {
      this.server.once('error', err => {
        this.listenError = err.code === 'EADDRINUSE' ? `Port ${this.port} is already in use` : String(err.message ?? err)
        log(`⚠️  Could not start the phone server: ${this.listenError}`)
        resolve({ ok: false, error: this.listenError, code: err.code })
      })
      this.server.listen(this.port, this.bind, () => {
        this.listening = true
        resolve({ ok: true })
      })
    })
  }

  stop() {
    this.stopHeartbeat?.()
    for (const c of this.clients) c.ws.close(1001, 'server shutting down')
    for (const res of this.sseClients) res.end()
    this.server?.close()
  }

  // ── state for the dashboard ─────────────────────────────────────────────

  addActivity(direction, who, text, extra = {}) {
    this.activity.unshift({ ts: new Date().toISOString(), direction, who, text: preview(text, 160), ...extra })
    if (this.activity.length > 100) this.activity.length = 100
    this.stateChanged()
  }

  pairingUri(address) {
    const host = address || candidateAddresses()[0]?.address || '127.0.0.1'
    const name = osHostname().replace(/[^A-Za-z0-9._-]/g, '').slice(0, 32)
    return `visionclaude://pair?h=${encodeURIComponent(host)}&p=${this.port}&t=${this.token}&n=${encodeURIComponent(name)}`
  }

  state({ includeSecrets = false } = {}) {
    const addresses = candidateAddresses()
    return {
      name: 'VisionClaude',
      version: VERSION,
      mode: this.mode,
      platform: process.platform,
      node: process.version,
      hostname: osHostname(),
      uptimeSec: Math.round((Date.now() - this.startedAt) / 1000),
      port: this.port,
      bind: this.bind,
      listening: this.listening,
      listenError: this.listenError,
      addresses,
      preferred: addresses[0]?.address ?? null,
      wsl: isWsl(),
      claude: this.claudeStatus(),
      relayPermissions: this.relayPermissions,
      tts: { enabled: this.tts.enabled, voiceId: this.tts.voiceId, model: this.tts.modelId },
      clients: [...this.clients].map(c => ({
        id: c.id,
        device: c.device,
        app: c.app,
        version: c.version,
        platform: c.platform,
        remote: c.remote,
        connectedAt: c.connectedAt,
        lastSeenAt: c.lastSeenAt,
      })),
      pendingPermissions: [...this.pendingPermissions.values()],
      activity: this.activity.slice(0, 50),
      ...(includeSecrets ? { token: this.token } : {}),
    }
  }

  stateChanged() {
    if (!this.sseClients.size || this._stateTimer) return
    this._stateTimer = setTimeout(() => {
      this._stateTimer = null
      const payload = `event: state\ndata: ${JSON.stringify(this.state())}\n\n`
      for (const res of this.sseClients) res.write(payload)
    }, 150)
  }

  // ── outbound to phones ──────────────────────────────────────────────────

  get clientCount() {
    return this.clients.size
  }

  _send(client, msg) {
    if (client.ws.readyState !== READY_STATE.OPEN) return false
    return client.ws.send(JSON.stringify(msg)) !== false
  }

  broadcast(msg, filter = () => true) {
    let n = 0
    for (const c of this.clients) if (filter(c) && this._send(c, msg)) n++
    return n
  }

  /**
   * Sends Claude's reply to every connected phone. Text goes out immediately;
   * ElevenLabs audio follows as a separate message when it is ready.
   */
  async sendReply({ text, replyTo, files = [], speak = true, edit = false, id } = {}) {
    const replyId = id ?? (edit && replyTo ? replyTo : nextId('r'))
    const attachments = this._publishFiles(files)
    const wantsAudio = speak && this.tts.enabled && Boolean(String(text ?? '').trim())
    const base = {
      type: 'reply',
      id: replyId,
      text: String(text ?? ''),
      ...(replyTo ? { reply_to: replyTo } : {}),
      ...(attachments.length ? { files: attachments } : {}),
      ...(edit ? { edit: true } : {}),
      speak,
    }
    const splitClients = c => c.features.has('split_audio')
    const delivered = this.broadcast({ ...base, audio: wantsAudio ? 'pending' : 'none' }, splitClients)
    const legacyCount = [...this.clients].filter(c => !splitClients(c)).length
    this.addActivity('out', 'claude', base.text, attachments.length ? { files: attachments.length } : {})

    if (!wantsAudio) {
      this.broadcast(base, c => !splitClients(c))
      return { id: replyId, delivered: delivered + legacyCount, audio: 'none' }
    }
    // Do not block the tool call on speech synthesis.
    this.tts.synthesize(base.text).then(result => {
      if (result.url) {
        this.broadcast({ type: 'audio', id: replyId, url: result.url }, splitClients)
        this.broadcast({ ...base, audio_url: result.url }, c => !splitClients(c))
      } else {
        log(`TTS: ${result.error}`)
        this.broadcast({ type: 'audio', id: replyId, error: result.error }, splitClients)
        this.broadcast(base, c => !splitClients(c))
      }
    })
    return { id: replyId, delivered: delivered + legacyCount, audio: 'pending' }
  }

  sendNotice(text, { speak = true, from = 'dashboard' } = {}) {
    const n = this.broadcast({ type: 'notice', id: nextId('n'), text: String(text), speak, from })
    this.addActivity('out', from, text)
    return n
  }

  sendThinking(text, id) {
    return this.broadcast({ type: 'thinking', text: String(text ?? ''), ...(id ? { id } : {}) })
  }

  setClaudeConnected(connected) {
    this.broadcast({ type: 'claude_status', connected: Boolean(connected) })
    this.stateChanged()
  }

  _publishFiles(paths) {
    const out = []
    for (const p of (Array.isArray(paths) ? paths : []).slice(0, 5)) {
      try {
        const st = statSync(p)
        if (!st.isFile() || st.size > 25 * 1024 * 1024) continue
        const ext = extname(p).toLowerCase()
        const name = `${randomBytes(12).toString('hex')}${ext.replace(/[^.a-z0-9]/g, '')}`
        copyFileSync(p, join(OUTBOX_DIR, name))
        out.push({ url: `/files/${name}`, name: basename(p), mime: MIME[ext] ?? 'application/octet-stream', size: st.size })
      } catch (err) {
        log(`Could not attach ${p}: ${err.message}`)
      }
    }
    return out
  }

  // ── permission relay ────────────────────────────────────────────────────

  permissionRequest(params) {
    const entry = {
      request_id: String(params.request_id),
      tool_name: String(params.tool_name ?? ''),
      description: String(params.description ?? ''),
      input_preview: String(params.input_preview ?? ''),
      ts: new Date().toISOString(),
    }
    this.pendingPermissions.set(entry.request_id, entry)
    // Claude Code drops stale requests itself; keep our list from growing forever.
    if (this.pendingPermissions.size > 20) this.pendingPermissions.delete(this.pendingPermissions.keys().next().value)
    const n = this.broadcast({ type: 'permission_request', ...entry })
    this.addActivity('sys', 'claude-code', `Permission needed: ${entry.tool_name} — ${entry.description}`)
    return n
  }

  async resolvePermission(requestId, behavior, by) {
    const id = String(requestId ?? '').toLowerCase()
    const verdict = behavior === 'allow' ? 'allow' : 'deny'
    if (!/^[a-km-z]{5}$/.test(id)) return false
    const ok = (await this.onPermissionVerdict?.(id, verdict, by)) ?? false
    if (ok) {
      this.pendingPermissions.delete(id)
      this.broadcast({ type: 'permission_resolved', request_id: id, behavior: verdict, by })
      this.addActivity('sys', by, `${verdict === 'allow' ? 'Approved' : 'Denied'} request ${id}`)
    }
    return ok
  }

  // ── fresh frame on demand (capture_frame tool) ──────────────────────────

  requestFrame({ timeoutMs = 15000 } = {}) {
    const candidates = [...this.clients].filter(c => c.features.has('capture'))
    if (!candidates.length) {
      return Promise.reject(new Error('No phone that supports on-demand capture is connected.'))
    }
    candidates.sort((a, b) => b.lastSeenAt.localeCompare(a.lastSeenAt))
    const target = candidates[0]
    const requestId = randomBytes(6).toString('hex')
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingCaptures.delete(requestId)
        reject(new Error(`The phone did not send a frame within ${Math.round(timeoutMs / 1000)}s.`))
      }, timeoutMs)
      this.pendingCaptures.set(requestId, { resolve, reject, timer })
      this._send(target, { type: 'capture_request', request_id: requestId })
    })
  }

  _completeCapture(msg, client) {
    const pending = this.pendingCaptures.get(String(msg.request_id ?? ''))
    if (!pending) return
    this.pendingCaptures.delete(String(msg.request_id))
    clearTimeout(pending.timer)
    if (!msg.image) {
      pending.reject(new Error(msg.error ? `Phone could not capture: ${msg.error}` : 'Phone could not capture a frame.'))
      return
    }
    try {
      const saved = this.saveImage(Buffer.from(String(msg.image), 'base64'), cleanSource(msg.source, client.platform || 'phone'))
      this.addActivity('in', saved.device, '(frame captured on request)', { image: true })
      pending.resolve(saved)
    } catch (err) {
      pending.reject(err)
    }
  }

  // ── inbound from phones ─────────────────────────────────────────────────

  saveImage(buf, device) {
    if (!buf.length) throw new Error('empty image')
    if (buf.length > MAX_IMAGE) throw new Error('image too large')
    const kind = sniffImage(buf)
    if (!kind) throw new Error('unsupported image format')
    mkdirSync(INBOX_DIR, { recursive: true })
    const path = join(INBOX_DIR, `${Date.now()}-${device}-${randomBytes(3).toString('hex')}${kind.ext}`)
    writeFileSync(path, buf)
    return { path, mime: kind.mime, size: buf.length, device, base64: buf.toString('base64') }
  }

  /** Accepts a message from any transport (WebSocket, /upload, /message). */
  async ingest({ id, text, source, image, mode, modeName, modePrompt, client }) {
    const messageId = String(id || nextId('m')).slice(0, 64)
    const device = cleanSource(source, client?.platform || 'phone')
    const body = String(text ?? '').trim()

    // Typed "yes abcde" / "no abcde" answers a permission prompt instead of chatting.
    const verdict = PERMISSION_REPLY_RE.exec(body)
    if (verdict && this.pendingPermissions.has(verdict[2].toLowerCase())) {
      const ok = await this.resolvePermission(verdict[2], verdict[1].toLowerCase().startsWith('y') ? 'allow' : 'deny', device)
      return { id: messageId, delivered: ok, verdict: true }
    }

    let saved
    if (image?.length) {
      saved = this.saveImage(image, device)
      log(`📷 ${device} frame saved (${Math.round(saved.size / 1024)} KB)`)
    }
    if (!body && !saved) return { id: messageId, delivered: false, error: 'empty message' }

    this.addActivity('in', device, body || '(photo)', saved ? { image: true } : {})
    const result = await this.onMessage({
      id: messageId,
      text: body,
      device,
      imagePath: saved?.path,
      imageMime: saved?.mime,
      imageBase64: saved?.base64,
      mode: mode ? String(mode).slice(0, 48) : undefined,
      modeName: modeName ? String(modeName).slice(0, 48) : undefined,
      modePrompt: modePrompt ? String(modePrompt).slice(0, 4000) : undefined,
      client,
    })
    return { id: messageId, ...result }
  }

  // ── HTTP routing ────────────────────────────────────────────────────────

  _isAuthorized(req, url) {
    const auth = req.headers.authorization ?? ''
    if (auth.startsWith('Bearer ') && safeEqual(auth.slice(7).trim(), this.token)) return true
    if (safeEqual(req.headers['x-visionclaude-token'], this.token)) return true
    const q = url.searchParams.get('token')
    return q ? safeEqual(q, this.token) : false
  }

  /** Requests from a browser or tool on this computer, protected against DNS rebinding and cross-site calls. */
  _isLocal(req) {
    if (!isLoopbackAddress(req.socket.remoteAddress)) return false
    const host = String(req.headers.host ?? '')
    if (!/^(localhost|127\.0\.0\.1|\[::1\])(:\d+)?$/i.test(host)) return false
    const origin = req.headers.origin
    if (origin && origin !== `http://${host}`) return false
    return true
  }

  async _route(req, res) {
    const url = new URL(req.url ?? '/', 'http://localhost')
    const path = url.pathname
    const local = this._isLocal(req)
    const authed = this._isAuthorized(req, url)
    const method = req.method ?? 'GET'

    if (path === '/health' && method === 'GET') {
      return sendJson(
        res,
        200,
        {
          status: 'ok',
          name: 'visionclaude',
          mode: this.mode,
          version: VERSION,
          clients: this.clients.size,
          tts: this.tts.enabled,
          auth: 'required',
          claude_connected: Boolean(this.claudeStatus().connected),
        },
        { 'access-control-allow-origin': '*' },
      )
    }

    if (path === '/' && method === 'GET') {
      res.writeHead(200, {
        'content-type': 'text/html; charset=utf-8',
        'cache-control': 'no-store',
        'x-frame-options': 'DENY',
        'content-security-policy': "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; connect-src 'self'",
      })
      return res.end(readFileSync(join(PUBLIC_DIR, 'dashboard.html')))
    }

    if (path.startsWith('/files/') && method === 'GET') return this._serveFile(res, path.slice(7))

    // Local-only helpers for the dashboard.
    if (path === '/token' && method === 'GET') {
      if (!local) return sendJson(res, 403, { error: 'token only available from this computer' })
      return sendJson(res, 200, { token: this.token })
    }
    if (path === '/local-ip' && method === 'GET') {
      if (!local && !authed) return sendJson(res, 403, { error: 'forbidden' })
      const addrs = candidateAddresses()
      return sendJson(res, 200, { ips: addrs.map(a => a.address), preferred: addrs[0]?.address ?? 'unknown', candidates: addrs })
    }
    if (path === '/api/state' && method === 'GET') {
      if (!local && !authed) return sendJson(res, 403, { error: 'forbidden' })
      return sendJson(res, 200, this.state({ includeSecrets: local }))
    }
    if (path === '/api/events' && method === 'GET') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store', connection: 'keep-alive' })
      res.write(`event: state\ndata: ${JSON.stringify(this.state())}\n\n`)
      this.sseClients.add(res)
      const keepAlive = setInterval(() => res.write(': keep-alive\n\n'), 20000)
      req.on('close', () => {
        clearInterval(keepAlive)
        this.sseClients.delete(res)
      })
      return
    }
    if (path === '/api/pairing.svg' && method === 'GET') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      const ip = url.searchParams.get('ip') ?? undefined
      const valid = ip && candidateAddresses().some(a => a.address === ip)
      res.writeHead(200, { 'content-type': 'image/svg+xml', 'cache-control': 'no-store' })
      return res.end(qrSvg(this.pairingUri(valid ? ip : undefined), { ecc: 'M', border: 4 }))
    }
    if (path === '/api/pairing' && method === 'GET') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      const ip = url.searchParams.get('ip') ?? undefined
      return sendJson(res, 200, { uri: this.pairingUri(ip) })
    }
    if (path === '/api/voices' && method === 'GET') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      return sendJson(res, 200, { voices: await this.tts.listVoices(), current: this.tts.voiceId })
    }
    if ((path === '/api/tts' || path === '/config/tts') && method === 'POST') {
      if (!local && !authed) return sendJson(res, 403, { error: 'forbidden' })
      const body = await readJson(req, 64 * 1024)
      const updates = {}
      if (typeof body.key === 'string') updates.ELEVENLABS_API_KEY = body.key.trim()
      if (typeof body.voice_id === 'string' && /^[A-Za-z0-9]{4,64}$/.test(body.voice_id)) updates.ELEVENLABS_VOICE_ID = body.voice_id
      if (body.clear === true) updates.ELEVENLABS_API_KEY = ''
      if (!Object.keys(updates).length) return sendJson(res, 400, { error: 'nothing to update' })
      updateEnvFile(updates)
      this.tts.reload()
      log(`🎙  ElevenLabs settings updated (${this.tts.enabled ? 'enabled' : 'disabled'})`)
      this.stateChanged()
      return sendJson(res, 200, { ok: true, applied: true, enabled: this.tts.enabled, voiceId: this.tts.voiceId })
    }
    if (path === '/api/send' && method === 'POST') {
      if (!local && !authed) return sendJson(res, 403, { error: 'forbidden' })
      const body = await readJson(req, 64 * 1024)
      const text = String(body.text ?? '').trim()
      if (!text) return sendJson(res, 400, { error: 'missing text' })
      const delivered = this.sendNotice(text, { speak: body.speak !== false, from: 'dashboard' })
      return sendJson(res, 200, { ok: true, delivered })
    }
    if (path === '/api/permission' && method === 'POST') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      const body = await readJson(req, 16 * 1024)
      const ok = await this.resolvePermission(body.request_id, body.behavior, 'dashboard')
      return sendJson(res, ok ? 200 : 404, { ok })
    }
    if (path === '/api/rotate-token' && method === 'POST') {
      if (!local) return sendJson(res, 403, { error: 'forbidden' })
      this.token = generateToken()
      saveToken(this.token)
      for (const c of this.clients) c.ws.close(4001, 'token rotated')
      this.addActivity('sys', 'dashboard', 'Pairing token rotated — phones must pair again')
      return sendJson(res, 200, { ok: true, token: this.token })
    }

    // Phone endpoints (token required).
    if (path === '/activity' && method === 'GET') {
      if (!local && !authed) return sendJson(res, 401, { error: 'unauthorized' })
      return sendJson(res, 200, { activity: this.activity })
    }
    if (path === '/message' && method === 'POST') {
      if (!authed) return this._unauthorized(res)
      const body = await readJson(req, 1024 * 1024)
      const result = await this.ingest({ id: body.id, text: body.text, source: body.source ?? 'http', mode: body.mode, modePrompt: body.mode_prompt })
      return sendJson(res, 200, { ok: result.delivered, id: result.id, delivered_to: this.clients.size, clients: this.clients.size, ...(result.error ? { error: result.error } : {}) })
    }
    if (path === '/upload' && method === 'POST') {
      if (!authed) return this._unauthorized(res)
      const raw = await readBody(req)
      const form = await new Response(raw, { headers: { 'content-type': req.headers['content-type'] ?? '' } }).formData()
      const file = form.get('image') ?? form.get('file')
      const image = file && typeof file === 'object' && 'arrayBuffer' in file ? Buffer.from(await file.arrayBuffer()) : undefined
      if (form.get('request_id')) {
        this._completeCapture({ request_id: form.get('request_id'), image: image?.toString('base64'), source: form.get('source') }, { platform: 'phone' })
        res.writeHead(204)
        return res.end()
      }
      const result = await this.ingest({
        id: form.get('id'),
        text: form.get('text'),
        source: form.get('source') ?? 'iphone',
        image,
        mode: form.get('mode') ?? undefined,
        modePrompt: form.get('mode_prompt') ?? undefined,
      })
      if (!result.delivered && result.error) return sendJson(res, 400, { error: result.error })
      res.writeHead(204)
      return res.end()
    }
    if (path === '/chat' && method === 'POST') {
      if (!this.chatHandler) return sendJson(res, 404, { error: 'POST /chat is only available in gateway mode; use the WebSocket at /ws' })
      if (!authed && !local) return this._unauthorized(res)
      const body = await readJson(req)
      return sendJson(res, 200, await this.chatHandler(body))
    }

    sendJson(res, 404, { error: 'not found' })
  }

  _unauthorized(res) {
    return sendJson(res, 401, { error: 'unauthorized', hint: 'Pair the app again: scan the QR code on the dashboard, or copy the token.' })
  }

  _serveFile(res, name) {
    if (!/^[A-Za-z0-9._-]+$/.test(name) || name.includes('..')) return sendJson(res, 400, { error: 'bad file name' })
    const file = join(OUTBOX_DIR, name)
    if (!existsSync(file)) return sendJson(res, 404, { error: 'not found' })
    const st = statSync(file)
    res.writeHead(200, {
      'content-type': MIME[extname(name).toLowerCase()] ?? 'application/octet-stream',
      'content-length': st.size,
      'cache-control': 'private, max-age=3600',
    })
    createReadStream(file).pipe(res)
  }

  // ── WebSocket ───────────────────────────────────────────────────────────

  _upgrade(req, socket, head) {
    const url = new URL(req.url ?? '/', 'http://localhost')
    if (url.pathname !== '/ws') {
      socket.end('HTTP/1.1 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n')
      return
    }
    if (!this._isAuthorized(req, url)) {
      const body = JSON.stringify({ error: 'unauthorized' })
      socket.end(`HTTP/1.1 401 Unauthorized\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n${body}`)
      log(`🔒 rejected WebSocket from ${req.socket.remoteAddress} (bad or missing token)`)
      return
    }
    const ws = acceptUpgrade(req, socket, head, { maxPayload: 32 * 1024 * 1024 })
    if (!ws) return
    const now = new Date().toISOString()
    const client = {
      id: randomBytes(4).toString('hex'),
      ws,
      device: String(req.headers['user-agent'] ?? 'phone').slice(0, 60),
      app: 'unknown',
      version: '',
      platform: /iphone|ios|cfnetwork|darwin/i.test(String(req.headers['user-agent'] ?? '')) ? 'iphone' : 'phone',
      features: new Set(),
      remote: req.socket.remoteAddress?.replace(/^::ffff:/, '') ?? '',
      connectedAt: now,
      lastSeenAt: now,
    }
    this.clients.add(client)
    log(`📱 phone connected from ${client.remote} (${this.clients.size} connected)`)
    this.addActivity('sys', 'phone', `Connected from ${client.remote}`)
    if (!loadSettings().firstPairedAt) saveSettings({ firstPairedAt: now })

    this._send(client, {
      type: 'status',
      status: 'connected',
      mode: this.mode,
      server: 'visionclaude',
      server_version: VERSION,
      claude_connected: Boolean(this.claudeStatus().connected),
      features: ['split_audio', 'permission_relay', 'capture', 'notice', 'ack'],
      tts: this.tts.enabled,
    })
    for (const p of this.pendingPermissions.values()) this._send(client, { type: 'permission_request', ...p })

    ws.on('message', (data, isBinary) => {
      client.lastSeenAt = new Date().toISOString()
      if (isBinary) return
      this._onClientMessage(client, data).catch(err => {
        log('WebSocket message error:', err?.message ?? err)
        this._send(client, { type: 'error', message: String(err?.message ?? err) })
      })
    })
    ws.on('close', code => {
      this.clients.delete(client)
      log(`📱 phone disconnected (${code}); ${this.clients.size} connected`)
      this.addActivity('sys', client.device, `Disconnected (${code})`)
    })
    ws.on('error', () => {})
  }

  async _onClientMessage(client, text) {
    let msg
    try {
      msg = JSON.parse(text)
    } catch {
      return this._send(client, { type: 'error', message: 'messages must be JSON' })
    }
    const type = msg.type ?? 'message'
    switch (type) {
      case 'hello': {
        client.device = String(msg.device ?? client.device).slice(0, 60)
        client.app = String(msg.app ?? client.app).slice(0, 40)
        client.version = String(msg.version ?? '').slice(0, 20)
        client.platform = cleanSource(msg.platform, client.platform)
        client.features = new Set((Array.isArray(msg.features) ? msg.features : []).map(String))
        this.addActivity('sys', client.device, `${client.app} ${client.version} ready`)
        return
      }
      case 'ping':
        return this._send(client, { type: 'pong', ts: Date.now() })
      case 'permission': {
        const ok = await this.resolvePermission(msg.request_id, msg.behavior, client.device)
        if (!ok) this._send(client, { type: 'error', message: `No pending permission request ${msg.request_id}` })
        return
      }
      case 'capture_response':
        return this._completeCapture(msg, client)
      case 'message': {
        let image
        if (msg.image) {
          image = Buffer.from(String(msg.image), 'base64')
          if (!image.length) image = undefined
        }
        const result = await this.ingest({
          id: msg.id,
          text: msg.text,
          source: msg.source ?? client.platform,
          image,
          mode: msg.mode,
          modeName: msg.mode_name,
          modePrompt: msg.mode_prompt,
          client,
        })
        if (client.features.has('ack') || client.app !== 'unknown') {
          this._send(client, { type: 'ack', id: result.id, delivered: Boolean(result.delivered), ...(result.error ? { error: result.error } : {}) })
        }
        return
      }
      default:
        return this._send(client, { type: 'error', message: `unknown message type ${type}` })
    }
  }
}
