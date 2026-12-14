#!/usr/bin/env node
// Test phone: talks to a running Clairvoyant server from this computer, the same way the
// Android app does. Use it to check the computer side (server + Claude Code) before you
// pick up the phone, or to tell a phone problem from a computer problem.
//
//   node src/phone-sim.mjs                       chat from the terminal
//   node src/phone-sim.mjs --photo desk.jpg      every message carries that photo
//   node src/phone-sim.mjs --check               connect, report status, exit
//   node src/phone-sim.mjs --say "What is this?" --photo desk.jpg
//                                                 send one message, print the reply, exit
//
// Options: --host <addr> (default 127.0.0.1), --port <n> (default CLAIRVOYANT_PORT or 18790),
// --token <t> (default: the pairing token saved on this computer), --timeout <seconds> (default 180),
// --mode <name> (adds a specialist mode, like the chips in the app), --deny (answer every
// approval prompt with "no" instead of asking).
//
// In chat mode: /photo <file> sets the photo, /nophoto clears it, /quit exits.
// Approval prompts from Claude Code are shown with a y/n question, like on the phone.

import { existsSync, readFileSync } from 'node:fs'
import { basename } from 'node:path'
import { createInterface } from 'node:readline'
import { envInt, loadEnvFiles, TOKEN_FILE, VERSION } from './config.mjs'

export function parseArgs(argv) {
  const opts = { host: '127.0.0.1', port: null, token: null, photo: null, say: null, check: false, timeout: 180, mode: null, deny: false }
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i]
    const val = () => {
      const v = argv[++i]
      if (v === undefined) throw new Error(`${a} needs a value`)
      return v
    }
    if (a === '--host') opts.host = val()
    else if (a === '--port') opts.port = Number(val())
    else if (a === '--token') opts.token = val()
    else if (a === '--photo') opts.photo = val()
    else if (a === '--say') opts.say = val()
    else if (a === '--timeout') opts.timeout = Number(val())
    else if (a === '--mode') opts.mode = val()
    else if (a === '--check') opts.check = true
    else if (a === '--deny') opts.deny = true
    else if (a === '-h' || a === '--help') opts.help = true
    else throw new Error(`unknown option ${a}`)
  }
  return opts
}

/** Reads a JPEG or PNG and returns it as base64, or throws with a plain message. */
export function loadPhoto(file) {
  if (!existsSync(file)) throw new Error(`photo not found: ${file}`)
  const buf = readFileSync(file)
  const jpeg = buf[0] === 0xff && buf[1] === 0xd8
  const png = buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47
  if (!jpeg && !png) throw new Error(`${basename(file)} is not a JPEG or PNG`)
  if (buf.length > 20 * 1024 * 1024) throw new Error(`${basename(file)} is over 20 MB`)
  return buf.toString('base64')
}

const out = (...lines) => process.stdout.write(lines.join('\n') + '\n')

async function main() {
  let opts
  try {
    opts = parseArgs(process.argv.slice(2))
  } catch (err) {
    out(`phone-sim: ${err.message} (try --help)`)
    process.exit(2)
  }
  if (opts.help) {
    out(readFileSync(new URL(import.meta.url)).toString().split('\n').filter(l => l.startsWith('//')).map(l => l.slice(3)).join('\n'))
    return
  }
  if (typeof WebSocket !== 'function') {
    out('The phone simulator needs Node.js 22 or newer (it uses the built-in WebSocket client).')
    process.exit(2)
  }

  loadEnvFiles()
  const port = opts.port ?? envInt('CLAIRVOYANT_PORT', 18790)
  let token = opts.token
  if (!token) {
    try {
      token = readFileSync(TOKEN_FILE, 'utf8').trim()
    } catch {
      out(`No pairing token at ${TOKEN_FILE}.`, 'Start the server once (scripts/start or the echo test), or pass --token.')
      process.exit(2)
    }
  }

  let photo = null
  if (opts.photo) {
    try {
      photo = loadPhoto(opts.photo)
    } catch (err) {
      out(`phone-sim: ${err.message}`)
      process.exit(2)
    }
  }

  // Health first: tells "server not running" apart from "token rejected".
  const base = `http://${opts.host.includes(':') ? `[${opts.host}]` : opts.host}:${port}`
  let health
  try {
    const res = await fetch(`${base}/health`, { signal: AbortSignal.timeout(5000) })
    health = await res.json()
  } catch {
    out(`Nothing answered at ${base}.`, 'Is the server running? Start it with scripts/start (or scripts/echo-test), then try again.')
    process.exit(1)
  }

  const ws = new WebSocket(`${base.replace('http', 'ws')}/ws?token=${encodeURIComponent(token)}`)
  let opened = false
  let pendingId = null
  let waiting = 0 // messages sent and not yet answered
  let inputDone = false
  let rl = null
  let lastStatus = null
  const permissionQueue = []

  const send = obj => ws.send(JSON.stringify(obj))
  const prompt = () => rl && !permissionQueue.length && rl.prompt()
  const finish = code => {
    try {
      ws.close()
    } catch {}
    rl?.close()
    process.exit(code)
  }

  const askPermission = req => {
    out('', `Claude Code asks: ${req.tool_name}${req.description ? ` - ${req.description}` : ''}`)
    if (req.input_preview) out(`  ${String(req.input_preview).slice(0, 400)}`)
    if (opts.deny || !process.stdin.isTTY) {
      out('  Answering no.')
      return send({ type: 'permission', request_id: req.request_id, behavior: 'deny' })
    }
    permissionQueue.push(req)
    if (permissionQueue.length === 1) nextPermission()
  }
  const nextPermission = () => {
    const req = permissionQueue[0]
    if (!req) return prompt()
    const ask = rl ?? createInterface({ input: process.stdin, output: process.stdout })
    ask.question('  Allow? (y/n) ', answer => {
      if (!rl) ask.close()
      const behavior = /^\s*y/i.test(answer) ? 'allow' : 'deny'
      send({ type: 'permission', request_id: req.request_id, behavior })
      permissionQueue.shift()
      nextPermission()
    })
  }

  // Piped input ends before replies come back, so wait for them (up to --timeout).
  const endInput = () => {
    inputDone = true
    if (!waiting || process.stdin.isTTY) return finish(0)
    setTimeout(() => finish(1), opts.timeout * 1000).unref?.()
  }
  const answered = () => {
    waiting = Math.max(0, waiting - 1)
    if (inputDone && !waiting) finish(0)
  }

  const sendMessage = text => {
    pendingId = `t${Date.now().toString(36)}`
    waiting++
    send({
      type: 'message',
      id: pendingId,
      text,
      source: 'android',
      ...(photo ? { image: photo } : {}),
      ...(opts.mode ? { mode: opts.mode.toLowerCase(), mode_name: opts.mode } : {}),
    })
  }

  const timer = setTimeout(() => {
    out(opened ? `No reply within ${opts.timeout} seconds.` : 'The server did not accept the connection in time.')
    if (opened && lastStatus && !lastStatus.claude_connected && lastStatus.mode === 'channel') {
      out('The server says Claude Code is not connected. Start Claude Code with scripts/start so it loads the channel.')
    }
    finish(1)
  }, (opts.check ? 15 : opts.timeout) * 1000)
  if (!opts.say && !opts.check) timer.unref()

  ws.addEventListener('open', () => {
    opened = true
    send({ type: 'hello', app: 'clairvoyant-test-phone', version: VERSION, device: 'test phone (this computer)', platform: 'cli', features: ['permission_relay', 'capture', 'notice', 'ack'] })
  })

  ws.addEventListener('close', e => {
    if (!opened) return
    if (e.code === 4001) {
      out('The pairing token was changed on the dashboard. Run this again so the new token is read.')
    } else {
      out(`Disconnected (${e.code}${e.reason ? ` ${e.reason}` : ''}).`)
    }
    finish(1)
  })
  ws.addEventListener('error', () => {
    // /health answered, so a handshake that fails means the token was not accepted.
    if (!opened) {
      out('The server is running but refused the pairing token.', 'If you pressed "New token" on the dashboard, run this again so the new token is read, or pass --token.')
      finish(1)
    }
  })

  ws.addEventListener('message', e => {
    let msg
    try {
      msg = JSON.parse(e.data)
    } catch {
      return
    }
    switch (msg.type) {
      case 'status': {
        lastStatus = msg
        const claude = msg.mode === 'channel' ? (msg.claude_connected ? 'Claude Code connected' : 'Claude Code NOT connected') : `${msg.mode} mode`
        out(`Connected to ${health?.name ?? 'Clairvoyant'} at ${base} (${claude}).`)
        if (opts.check) {
          clearTimeout(timer)
          finish(msg.mode === 'channel' && !msg.claude_connected ? 1 : 0)
        } else if (opts.say) {
          out(`You: ${opts.say}${photo ? ' [photo]' : ''}`)
          sendMessage(opts.say)
        } else {
          out('Type a message and press Enter. /photo <file>, /nophoto, /quit.')
          rl = createInterface({ input: process.stdin, output: process.stdout, prompt: photo ? 'You [photo]> ' : 'You> ' })
          rl.on('line', line => {
            const text = line.trim()
            if (!text) return prompt()
            if (text === '/quit') return endInput()
            if (text === '/nophoto') {
              photo = null
              rl.setPrompt('You> ')
              return prompt()
            }
            if (text.startsWith('/photo ')) {
              try {
                photo = loadPhoto(text.slice(7).trim())
                rl.setPrompt('You [photo]> ')
              } catch (err) {
                out(err.message)
              }
              return prompt()
            }
            sendMessage(text)
          })
          rl.on('close', endInput)
          prompt()
        }
        break
      }
      case 'claude_status':
        out(msg.connected ? '(Claude Code connected)' : '(Claude Code disconnected)')
        break
      case 'ack':
        if (msg.delivered === false) {
          out(`Not delivered: ${msg.error ?? 'unknown reason'}`)
          if (opts.say) finish(1)
          answered()
        }
        break
      case 'thinking':
        out(`  … ${msg.text}`)
        break
      case 'reply':
        out(`Claude${msg.edit ? ' (edit)' : ''}: ${msg.text}`)
        for (const f of msg.files ?? []) out(`  file: ${base}${typeof f === 'string' ? f : f.url ?? ''}`)
        if (opts.say) {
          clearTimeout(timer)
          finish(0)
        }
        if (!msg.edit) answered()
        prompt()
        break
      case 'notice':
        out(`Dashboard says: ${msg.text}`)
        prompt()
        break
      case 'permission_request':
        askPermission(msg)
        break
      case 'permission_resolved':
        out(`  (approval ${msg.behavior === 'allow' ? 'given' : 'refused'}${msg.by ? ` on ${msg.by}` : ''})`)
        break
      case 'capture_request':
        if (photo) {
          out('  (Claude asked for a fresh photo; sending the current one)')
          send({ type: 'capture_response', request_id: msg.request_id, image: photo, source: 'android' })
        } else {
          out('  (Claude asked for a photo; none is set, use /photo <file>)')
          send({ type: 'capture_response', request_id: msg.request_id, error: 'The test phone has no photo set.' })
        }
        break
      case 'error':
        out(`Error: ${msg.message}`)
        if (opts.say) finish(1)
        answered()
        prompt()
        break
    }
  })
}

if (process.argv[1] && import.meta.url.endsWith(basename(process.argv[1]))) await main()
