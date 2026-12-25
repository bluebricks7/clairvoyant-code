#!/usr/bin/env node
// Clairvoyant channel for Claude Code (Windows, Linux and macOS).
//
// Claude Code starts this file as an MCP server (see .mcp.json) when you run:
//   claude --dangerously-load-development-channels server:clairvoyant
// Phone messages are pushed into the session as channel events; Claude answers
// with the reply tool, and tool-approval prompts can be relayed to the phone.

import { envBool, envInt, ensureDirs, loadEnvFiles, loadOrCreateToken, loadSettings, pruneOldFiles, VERSION } from './config.mjs'
import { PhoneHub } from './hub.mjs'
import { log, preview } from './log.mjs'
import { negotiateProtocolVersion, StdioRpcServer } from './lib/mcp-stdio.mjs'
import { candidateAddresses, openBrowser } from './lib/net.mjs'
import { remember, REMEMBER_INSTRUCTIONS, REMEMBER_TOOL } from './remember.mjs'

if (process.argv.includes('--help') || process.argv.includes('-h')) {
  process.stderr.write(
    'Clairvoyant channel server. Claude Code starts it for you; see README.md.\n' +
      'Environment: CLAIRVOYANT_PORT (18790), CLAIRVOYANT_BIND (0.0.0.0), CLAIRVOYANT_TOKEN,\n' +
      'CLAIRVOYANT_PERMISSION_RELAY (1), CLAIRVOYANT_OPEN_DASHBOARD (auto), ELEVENLABS_API_KEY.\n',
  )
  process.exit(0)
}

loadEnvFiles()
ensureDirs()
pruneOldFiles()

const PORT = envInt('CLAIRVOYANT_PORT', 18790)
const RELAY = envBool('CLAIRVOYANT_PERMISSION_RELAY', true)
const REMEMBER_DIR = process.env.CLAIRVOYANT_REMEMBER_DIR || ''

const INSTRUCTIONS = [
  "Clairvoyant connects the user's phone camera, microphone and speaker (or Meta Ray-Ban glasses) to this session.",
  '',
  'Messages from the user arrive as <channel source="clairvoyant" message_id="..." device="..." ...>.',
  'The text is speech-to-text, so expect small transcription mistakes and read for intent.',
  '- If the tag has image_path, it is a photo of what the user is looking at right now. Use the Read tool on that path before answering anything visual.',
  '- If the tag has mode="...", the user picked a specialist mode in the app; follow the mode instructions included in the message.',
  '',
  'How to answer:',
  '- The user cannot see this terminal. Everything they should hear must go through the reply tool. Pass the message_id as reply_to.',
  '- Replies are read aloud. Keep them short and natural (one to three sentences) unless asked for detail. No markdown, lists, tables or code in spoken replies.',
  '- For tasks that take more than a few seconds, first reply briefly ("On it, checking your calendar"), then do the work, then reply with the result.',
  '- Call capture_frame when you need a fresh look through their camera, for example to check progress or to answer "tell me when".',
  '- For vision, be specific: read visible text exactly, name brands and models, and describe positions ("left of the sink").',
  '- Long details the user should read rather than hear: send them with reply and speak=false.',
  ...(REMEMBER_DIR ? [REMEMBER_INSTRUCTIONS] : []),
].join('\n')

const TOOLS = [
  {
    name: 'reply',
    description: "Send a reply to the user's phone or glasses. It is read aloud. This is the only way the user receives your answer.",
    inputSchema: {
      type: 'object',
      properties: {
        text: { type: 'string', description: 'What to tell the user, in plain conversational sentences.' },
        reply_to: { type: 'string', description: 'The message_id of the message you are answering.' },
        files: {
          type: 'array',
          items: { type: 'string' },
          description: 'Optional absolute paths of files (images, PDFs, text) to show on the phone.',
        },
        speak: { type: 'boolean', description: 'Read the text aloud (default true). Use false for long details meant to be read.' },
      },
      required: ['text'],
    },
    annotations: { title: 'Reply to phone', readOnlyHint: false, destructiveHint: false, openWorldHint: false },
  },
  {
    name: 'edit_message',
    description: 'Replace the text of a reply you already sent. The phone updates it without reading it aloud again.',
    inputSchema: {
      type: 'object',
      properties: {
        message_id: { type: 'string', description: 'The id that reply returned.' },
        text: { type: 'string' },
      },
      required: ['message_id', 'text'],
    },
    annotations: { title: 'Edit reply', readOnlyHint: false, destructiveHint: false, openWorldHint: false },
  },
  {
    name: 'capture_frame',
    description: "Take a fresh photo from the user's phone camera or glasses right now and return it.",
    inputSchema: {
      type: 'object',
      properties: {
        reason: { type: 'string', description: 'Optional short note shown on the phone, like "Checking the gauge again".' },
      },
    },
    annotations: { title: 'Look through the camera', readOnlyHint: true, openWorldHint: false },
  },
  ...(REMEMBER_DIR ? [REMEMBER_TOOL] : []),
]

// ── MCP side ──────────────────────────────────────────────────────────────

const rpc = new StdioRpcServer()
const claude = { initialized: false, client: null, protocolVersion: null }
const lastModePrompt = new Map() // device -> last mode prompt delivered, so it is only repeated on change

function claudeStatus() {
  return {
    connected: claude.initialized && !rpc.closed,
    client: claude.client ? `${claude.client.name ?? 'client'} ${claude.client.version ?? ''}`.trim() : null,
    protocolVersion: claude.protocolVersion,
    relay: RELAY,
  }
}

const hub = new PhoneHub({
  mode: 'channel',
  port: PORT,
  bind: process.env.CLAIRVOYANT_BIND || '0.0.0.0',
  token: loadOrCreateToken(),
  relayPermissions: RELAY,
  claudeStatus,
  onMessage: async msg => {
    if (!claudeStatus().connected) {
      return { delivered: false, error: 'Claude Code is not connected to the channel yet.' }
    }
    const lines = []
    const modeKey = msg.device
    if (msg.modePrompt && lastModePrompt.get(modeKey) !== msg.modePrompt) {
      lines.push(`[Mode: ${msg.modeName ?? msg.mode ?? 'custom'}. ${msg.modePrompt}]`)
      lastModePrompt.set(modeKey, msg.modePrompt)
    } else if (!msg.modePrompt && lastModePrompt.has(modeKey)) {
      lastModePrompt.delete(modeKey)
    }
    lines.push(msg.text || '(The user sent a photo without saying anything. Describe what you see.)')

    const meta = {
      chat_id: msg.device,
      message_id: msg.id,
      device: msg.device,
      user: 'phone',
      ts: new Date().toISOString(),
    }
    if (msg.imagePath) meta.image_path = msg.imagePath
    if (msg.imagePath) meta.file_path = msg.imagePath // same as the original VisionClaude attribute
    if (msg.mode) meta.mode = msg.modeName ?? msg.mode

    const sent = rpc.notify('notifications/claude/channel', { content: lines.join('\n'), meta })
    log(`← ${msg.device}: ${preview(msg.text, 60)}${msg.imagePath ? ' [+image]' : ''}`)
    return sent ? { delivered: true } : { delivered: false, error: 'Claude Code connection is closed.' }
  },
  onPermissionVerdict: async (requestId, behavior, by) => {
    const ok = rpc.notify('notifications/claude/channel/permission', { request_id: requestId, behavior })
    log(`🔐 ${behavior} ${requestId} (from ${by})`)
    return ok
  },
})

function textResult(text, isError = false) {
  return { content: [{ type: 'text', text }], ...(isError ? { isError: true } : {}) }
}

function hubProblem() {
  if (hub.listening) return null
  return (
    `The Clairvoyant phone server is not running (${hub.listenError ?? 'not started'}). ` +
    `Another Claude Code session may already own port ${PORT}; close it or set CLAIRVOYANT_PORT.`
  )
}

rpc.onRequest('initialize', params => {
  claude.client = params?.clientInfo ?? null
  claude.protocolVersion = negotiateProtocolVersion(params?.protocolVersion)
  return {
    protocolVersion: claude.protocolVersion,
    capabilities: {
      tools: {},
      experimental: {
        'claude/channel': {},
        ...(RELAY ? { 'claude/channel/permission': {} } : {}),
      },
    },
    serverInfo: { name: 'clairvoyant', title: 'Clairvoyant', version: VERSION },
    instructions: INSTRUCTIONS,
  }
})

rpc.onNotification('notifications/initialized', () => {
  claude.initialized = true
  log(`🤝 Claude Code connected${claude.client ? ` (${claude.client.name} ${claude.client.version ?? ''})` : ''}`)
  hub.setClaudeConnected(true)
  hub.addActivity('sys', 'claude-code', 'Claude Code session connected')
})

rpc.onRequest('ping', () => ({}))
rpc.onRequest('tools/list', () => ({ tools: TOOLS }))

rpc.onRequest('tools/call', async params => {
  const name = params?.name
  const args = params?.arguments ?? {}
  try {
    switch (name) {
      case 'reply': {
        const problem = hubProblem()
        if (problem) return textResult(problem, true)
        const text = String(args.text ?? '')
        if (!text.trim() && !(Array.isArray(args.files) && args.files.length)) return textResult('reply needs text', true)
        const result = await hub.sendReply({
          text,
          replyTo: args.reply_to ? String(args.reply_to) : undefined,
          files: Array.isArray(args.files) ? args.files.map(String) : [],
          speak: args.speak !== false,
        })
        log(`→ reply: ${preview(text)}`)
        if (!result.delivered) {
          return textResult(`No phone is connected, so the user did not get this reply (id ${result.id}). They can reconnect the app; the reply is in the dashboard log.`, true)
        }
        return textResult(`sent ${result.id} to ${result.delivered} device(s)${result.audio === 'pending' ? ' with voice' : ''}`)
      }
      case 'edit_message': {
        const problem = hubProblem()
        if (problem) return textResult(problem, true)
        if (!args.message_id) return textResult('edit_message needs message_id', true)
        await hub.sendReply({ text: String(args.text ?? ''), replyTo: String(args.message_id), edit: true, speak: false })
        return textResult('ok')
      }
      case 'capture_frame': {
        const problem = hubProblem()
        if (problem) return textResult(problem, true)
        if (args.reason) hub.sendThinking(String(args.reason))
        const frame = await hub.requestFrame({ timeoutMs: 15000 })
        return {
          content: [
            { type: 'image', data: frame.base64, mimeType: frame.mime },
            { type: 'text', text: `Fresh frame from ${frame.device}, saved at ${frame.path}` },
          ],
        }
      }
      case 'remember': {
        if (!REMEMBER_DIR) return textResult('remember is not set up on this server', true)
        const saved = remember(REMEMBER_DIR, args)
        log(`🗂  remembered ${saved.id}${saved.photo ? ' [+photo]' : ''}`)
        return textResult(`Saved "${saved.title}"${saved.photo ? ' with the photo' : ' without a photo'}. It is queued and appears in Freya OS after the next sync.`)
      }
      default:
        return textResult(`unknown tool: ${name}`, true)
    }
  } catch (err) {
    return textResult(`${name}: ${err?.message ?? err}`, true)
  }
})

if (RELAY) {
  rpc.onNotification('notifications/claude/channel/permission_request', params => {
    if (!params?.request_id) return
    const n = hub.permissionRequest(params)
    log(`🔐 permission request ${params.request_id} for ${params.tool_name} (sent to ${n} phone(s))`)
  })
}

rpc.on('close', reason => {
  log(`Claude Code disconnected (${reason}); shutting down.`)
  hub.stop()
  setTimeout(() => process.exit(0), 300).unref()
})

process.on('uncaughtException', err => log('Uncaught error:', err))
process.on('unhandledRejection', err => log('Unhandled rejection:', err))
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    hub.stop()
    process.exit(0)
  })
}

rpc.start()

// ── phone side ────────────────────────────────────────────────────────────

const started = await hub.start()
if (started.ok) {
  const best = candidateAddresses()[0]?.address ?? 'this-computer'
  log(`🚀 Clairvoyant ${VERSION} channel listening on port ${PORT}`)
  log(`   Dashboard (pair your phone here): http://localhost:${PORT}`)
  log(`   Phone address: ${best}:${PORT}`)
  log(`   Voice: ${hub.tts.enabled ? 'ElevenLabs' : 'phone text-to-speech'} · permission relay: ${RELAY ? 'on' : 'off'}`)
  const openSetting = process.env.CLAIRVOYANT_OPEN_DASHBOARD
  const shouldOpen = openSetting === undefined || openSetting === '' ? !loadSettings().firstPairedAt : envBool('CLAIRVOYANT_OPEN_DASHBOARD', false)
  // Wait a moment: `claude mcp list` health checks start and stop this server within a
  // second, and those should not pop open a browser tab.
  if (shouldOpen) {
    setTimeout(() => {
      if (!rpc.closed && claude.initialized) openBrowser(`http://localhost:${PORT}/`)
    }, 4000).unref()
  }
} else if (started.code === 'EADDRINUSE') {
  log(`Another program (maybe another Claude Code session) is using port ${PORT}. Phone features are off in this session.`)
}

setInterval(() => pruneOldFiles(), 3600_000).unref()
