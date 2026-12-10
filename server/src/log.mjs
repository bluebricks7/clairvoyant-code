// Logging that never touches stdout: in channel mode stdout carries the MCP protocol.
// Lines go to stderr and to ~/.claude/channels/visionclaude/server.log (rotated at 1 MB).

import { appendFileSync, mkdirSync, renameSync, statSync } from 'node:fs'
import { dirname } from 'node:path'
import { LOG_FILE } from './config.mjs'

const MAX_LOG_BYTES = 1024 * 1024
let fileLoggingBroken = false
let checks = 0

function writeFileLine(line) {
  if (fileLoggingBroken) return
  try {
    if (checks++ % 200 === 0) {
      try {
        if (statSync(LOG_FILE).size > MAX_LOG_BYTES) renameSync(LOG_FILE, LOG_FILE + '.1')
      } catch {
        mkdirSync(dirname(LOG_FILE), { recursive: true })
      }
    }
    appendFileSync(LOG_FILE, line + '\n')
  } catch {
    fileLoggingBroken = true
  }
}

export function log(...parts) {
  const text = parts.map(p => (typeof p === 'string' ? p : p instanceof Error ? p.stack || p.message : JSON.stringify(p))).join(' ')
  const line = `[visionclaude] ${text}`
  process.stderr.write(line + '\n')
  writeFileLine(`${new Date().toISOString()} ${text}`)
}

export function preview(text, max = 80) {
  const s = String(text ?? '').replace(/\s+/g, ' ').trim()
  return s.length > max ? s.slice(0, max - 1) + '…' : s
}
