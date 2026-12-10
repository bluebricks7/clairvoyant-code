// Shared configuration: paths, the .env file, the pairing token and persisted settings.
// Works the same on Windows, Linux and macOS.

import { randomBytes } from 'node:crypto'
import {
  chmodSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  renameSync,
  statSync,
  unlinkSync,
  writeFileSync,
} from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

export const VERSION = '1.0.0'
export const SERVER_DIR = join(dirname(fileURLToPath(import.meta.url)), '..')
export const PUBLIC_DIR = join(SERVER_DIR, 'public')

/** Same location as the original VisionClaude channel, so existing tokens keep working. */
export const STATE_DIR = process.env.VISIONCLAUDE_HOME || join(homedir(), '.claude', 'channels', 'visionclaude')
export const INBOX_DIR = join(STATE_DIR, 'inbox')
export const OUTBOX_DIR = join(STATE_DIR, 'outbox')
export const ENV_FILE = join(STATE_DIR, '.env')
export const TOKEN_FILE = join(STATE_DIR, '.channel-token')
export const SETTINGS_FILE = join(STATE_DIR, 'settings.json')
export const LOG_FILE = join(STATE_DIR, 'server.log')

export function ensureDirs() {
  for (const dir of [STATE_DIR, INBOX_DIR, OUTBOX_DIR]) mkdirSync(dir, { recursive: true })
}

/** Parses KEY=VALUE lines. Handles CRLF (Windows), comments, `export` and quotes. */
export function parseEnv(text) {
  const out = {}
  for (const raw of String(text).split(/\r?\n/)) {
    const line = raw.trim()
    if (!line || line.startsWith('#')) continue
    const m = line.match(/^(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$/)
    if (!m) continue
    let value = m[2].trim()
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1)
    } else {
      const hash = value.indexOf(' #')
      if (hash >= 0) value = value.slice(0, hash).trim()
    }
    out[m[1]] = value
  }
  return out
}

/** Loads ~/.claude/channels/visionclaude/.env (and optional extra files) without overriding real env vars. */
export function loadEnvFiles(extraFiles = []) {
  for (const file of [ENV_FILE, ...extraFiles]) {
    try {
      const values = parseEnv(readFileSync(file, 'utf8'))
      for (const [key, value] of Object.entries(values)) {
        if (process.env[key] === undefined) process.env[key] = value
      }
    } catch {
      /* missing file is fine */
    }
  }
}

function writeFileAtomic(file, content, mode) {
  mkdirSync(dirname(file), { recursive: true })
  const tmp = `${file}.${process.pid}.tmp`
  writeFileSync(tmp, content, mode ? { mode } : undefined)
  renameSync(tmp, file)
  if (mode) {
    try {
      chmodSync(file, mode)
    } catch {
      /* not supported on Windows */
    }
  }
}

/** Sets or removes KEY=VALUE pairs in the .env file, keeping every other line as it was. */
export function updateEnvFile(updates) {
  let lines = []
  try {
    lines = readFileSync(ENV_FILE, 'utf8').split(/\r?\n/)
  } catch {
    /* new file */
  }
  const pending = new Map(Object.entries(updates))
  const out = []
  for (const line of lines) {
    const m = line.match(/^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=/)
    if (m && pending.has(m[1])) {
      const value = pending.get(m[1])
      pending.delete(m[1])
      if (value !== null && value !== undefined && value !== '') out.push(`${m[1]}=${value}`)
      continue
    }
    out.push(line)
  }
  for (const [key, value] of pending) {
    if (value !== null && value !== undefined && value !== '') out.push(`${key}=${value}`)
  }
  while (out.length && out[out.length - 1].trim() === '') out.pop()
  writeFileAtomic(ENV_FILE, out.join('\n') + '\n', 0o600)
  for (const [key, value] of Object.entries(updates)) {
    if (value === null || value === undefined || value === '') delete process.env[key]
    else process.env[key] = String(value)
  }
}

export function generateToken() {
  return randomBytes(16).toString('hex')
}

/** Returns the pairing token: VISIONCLAUDE_TOKEN, else the saved one, else a new one. */
export function loadOrCreateToken() {
  if (process.env.VISIONCLAUDE_TOKEN && process.env.VISIONCLAUDE_TOKEN.length >= 16) {
    return process.env.VISIONCLAUDE_TOKEN
  }
  try {
    const existing = readFileSync(TOKEN_FILE, 'utf8').trim()
    if (existing.length >= 16) return existing
  } catch {
    /* create below */
  }
  const token = generateToken()
  writeFileAtomic(TOKEN_FILE, token, 0o600)
  return token
}

export function saveToken(token) {
  writeFileAtomic(TOKEN_FILE, token, 0o600)
}

export function loadSettings() {
  try {
    return JSON.parse(readFileSync(SETTINGS_FILE, 'utf8'))
  } catch {
    return {}
  }
}

export function saveSettings(patch) {
  const next = { ...loadSettings(), ...patch }
  writeFileAtomic(SETTINGS_FILE, JSON.stringify(next, null, 2) + '\n')
  return next
}

/** Deletes inbox/outbox files older than maxAgeHours, so camera frames do not pile up on disk. */
export function pruneOldFiles(maxAgeHours = Number(process.env.VISIONCLAUDE_RETENTION_HOURS ?? 24)) {
  if (!(maxAgeHours > 0)) return 0
  const cutoff = Date.now() - maxAgeHours * 3600_000
  let removed = 0
  for (const dir of [INBOX_DIR, OUTBOX_DIR]) {
    if (!existsSync(dir)) continue
    for (const name of readdirSync(dir)) {
      const file = join(dir, name)
      try {
        const st = statSync(file)
        if (st.isFile() && st.mtimeMs < cutoff) {
          unlinkSync(file)
          removed++
        }
      } catch {
        /* raced with another process */
      }
    }
  }
  return removed
}

export function envInt(name, fallback) {
  const n = Number.parseInt(process.env[name] ?? '', 10)
  return Number.isFinite(n) ? n : fallback
}

export function envBool(name, fallback) {
  const v = process.env[name]
  if (v === undefined || v === '') return fallback
  return /^(1|true|yes|on)$/i.test(v)
}
