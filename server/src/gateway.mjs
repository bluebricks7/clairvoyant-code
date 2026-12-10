#!/usr/bin/env node
// Gateway mode: VisionClaude without Claude Code. Calls the Claude API directly with
// your ANTHROPIC_API_KEY and lets Claude use the tools of your MCP servers.
//   node src/gateway.mjs      (or: npm run gateway)

import { existsSync, readdirSync, readFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { envInt, ensureDirs, loadEnvFiles, loadOrCreateToken, pruneOldFiles, SERVER_DIR, VERSION } from './config.mjs'
import { nextId, PhoneHub } from './hub.mjs'
import { log, preview } from './log.mjs'
import { createMessage } from './lib/anthropic.mjs'
import { connectServer } from './lib/mcp-client.mjs'
import { candidateAddresses, openBrowser } from './lib/net.mjs'

loadEnvFiles([join(SERVER_DIR, '.env')])
ensureDirs()
pruneOldFiles()

const PORT = envInt('VISIONCLAUDE_PORT', 18790)
const API_KEY = process.env.ANTHROPIC_API_KEY ?? ''
const MODEL = process.env.VISIONCLAUDE_MODEL || process.env.CLAUDE_MODEL || 'claude-sonnet-5-5'
const MAX_TOKENS = envInt('VISIONCLAUDE_MAX_TOKENS', 1024)
const MAX_TOOL_ROUNDS = 10
const HISTORY_TURNS = 12
const KEEP_IMAGES = 2

if (!API_KEY) {
  log('ANTHROPIC_API_KEY is not set. Put it in server/.env or ~/.claude/channels/visionclaude/.env')
  process.exit(1)
}

// ── MCP servers ───────────────────────────────────────────────────────────

function claudeDesktopConfigPath() {
  if (process.platform === 'win32') return join(process.env.APPDATA ?? join(homedir(), 'AppData', 'Roaming'), 'Claude', 'claude_desktop_config.json')
  if (process.platform === 'darwin') return join(homedir(), 'Library', 'Application Support', 'Claude', 'claude_desktop_config.json')
  return join(process.env.XDG_CONFIG_HOME ?? join(homedir(), '.config'), 'Claude', 'claude_desktop_config.json')
}

function loadMcpConfig() {
  const candidates = process.env.VISIONCLAUDE_MCP_CONFIG
    ? [process.env.VISIONCLAUDE_MCP_CONFIG]
    : [join(SERVER_DIR, 'mcp-servers.json'), claudeDesktopConfigPath()]
  for (const file of candidates) {
    if (!existsSync(file)) continue
    try {
      const servers = JSON.parse(readFileSync(file, 'utf8')).mcpServers ?? {}
      if (Object.keys(servers).length) {
        log(`MCP servers from ${file}: ${Object.keys(servers).join(', ')}`)
        return servers
      }
    } catch (err) {
      log(`Could not read ${file}: ${err.message}`)
    }
  }
  log('No MCP servers configured (optional). See server/mcp-servers.example.json')
  return {}
}

const toolIndex = new Map() // Claude tool name -> { client, name }
const mcpTools = []
const mcpClients = []

function toolNameFor(server, tool) {
  let name = `${server}__${tool}`.replace(/[^A-Za-z0-9_-]/g, '_')
  if (name.length > 64) name = name.slice(0, 55) + '_' + Math.abs([...name].reduce((h, c) => (h * 31 + c.charCodeAt(0)) | 0, 7)).toString(36).slice(0, 8)
  return name
}

async function connectMcpServers() {
  const config = loadMcpConfig()
  await Promise.all(
    Object.entries(config).map(async ([server, cfg]) => {
      if (cfg.disabled) return
      try {
        const client = await connectServer(server, cfg)
        const tools = await client.listTools()
        mcpClients.push(client)
        for (const t of tools) {
          const name = toolNameFor(server, t.name)
          toolIndex.set(name, { client, name: t.name })
          mcpTools.push({ name, description: `[${server}] ${t.description ?? ''}`.slice(0, 1024), input_schema: t.inputSchema ?? { type: 'object', properties: {} } })
        }
        log(`🔌 ${server}: ${tools.length} tool(s)`)
      } catch (err) {
        log(`⚠️  ${server}: ${err.message}`)
      }
    }),
  )
}

// ── skills (SKILL.md files) ────────────────────────────────────────────────

function loadSkills() {
  const dirs = [join(SERVER_DIR, 'skills'), join(homedir(), '.claude', 'skills')]
  const skills = new Map()
  for (const dir of dirs) {
    if (!existsSync(dir)) continue
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const file = join(dir, entry.name, 'SKILL.md')
      if (!entry.isDirectory() || !existsSync(file)) continue
      const raw = readFileSync(file, 'utf8')
      const fm = raw.match(/^---\r?\n([\s\S]*?)\r?\n---/)
      const get = key => fm?.[1].match(new RegExp(`^${key}:\\s*(.+)$`, 'mi'))?.[1].trim().replace(/^["']|["']$/g, '')
      const name = get('name') ?? entry.name
      if (!skills.has(name)) skills.set(name, { name, description: get('description') ?? '', file })
    }
  }
  return skills
}
const skills = loadSkills()

// ── prompt and built-in tools ─────────────────────────────────────────────

const SYSTEM_PROMPT = `You are Claude, seeing the world through the user's phone camera or Meta Ray-Ban glasses and talking with them by voice.

Vision:
- Most messages include a current camera frame. Look at it carefully before answering.
- Be specific: read visible text exactly, name brands and models, describe where things are.
- If something is unclear in the image, say so instead of guessing.

Speaking:
- Your answer is read aloud. Keep it to one to three natural sentences unless the user asks for detail.
- No markdown, bullet points, tables or code. Do not say "in the image I can see"; just answer like a friend standing next to them.

Tools:
- Use tools when the user asks you to do something (email, calendar, notes and so on). You can combine what you see with tools.
- capture_frame takes a fresh photo when you need another look.
${skills.size ? `- Skills you can load with read_skill when relevant:\n${[...skills.values()].map(s => `  - ${s.name}: ${s.description}`).join('\n')}` : ''}`

const BUILTIN_TOOLS = [
  {
    name: 'capture_frame',
    description: "Take a fresh photo from the user's camera or glasses and look at it.",
    input_schema: { type: 'object', properties: {} },
  },
  ...(skills.size
    ? [
        {
          name: 'read_skill',
          description: 'Load the full instructions of a skill by name.',
          input_schema: { type: 'object', properties: { name: { type: 'string' } }, required: ['name'] },
        },
      ]
    : []),
]

function mcpResultToBlocks(result) {
  const blocks = []
  for (const item of result?.content ?? []) {
    if (item.type === 'text') blocks.push({ type: 'text', text: item.text })
    else if (item.type === 'image' && item.data) blocks.push({ type: 'image', source: { type: 'base64', media_type: item.mimeType ?? 'image/png', data: item.data } })
    else blocks.push({ type: 'text', text: JSON.stringify(item).slice(0, 20000) })
  }
  if (result?.structuredContent && !blocks.length) blocks.push({ type: 'text', text: JSON.stringify(result.structuredContent).slice(0, 20000) })
  return blocks.length ? blocks : [{ type: 'text', text: '(no output)' }]
}

async function runTool(name, input, ctx) {
  if (name === 'capture_frame') {
    const frame = await hub.requestFrame({ timeoutMs: 15000 })
    return [{ type: 'image', source: { type: 'base64', media_type: frame.mime, data: frame.base64 } }]
  }
  if (name === 'read_skill') {
    const skill = skills.get(String(input?.name ?? ''))
    if (!skill) throw new Error(`No skill named ${input?.name}`)
    return [{ type: 'text', text: readFileSync(skill.file, 'utf8') }]
  }
  const target = toolIndex.get(name)
  if (!target) throw new Error(`Unknown tool ${name}`)
  ctx.onProgress?.(`Using ${target.name.replace(/_/g, ' ')}…`)
  const result = await target.client.callTool(target.name, input)
  if (result?.isError) throw Object.assign(new Error('tool reported an error'), { blocks: mcpResultToBlocks(result) })
  return mcpResultToBlocks(result)
}

// ── conversations ─────────────────────────────────────────────────────────

const conversations = new Map() // id -> { messages, lastUsed, queue }

function conversation(id) {
  let c = conversations.get(id)
  if (!c) {
    c = { messages: [], lastUsed: Date.now(), queue: Promise.resolve() }
    conversations.set(id, c)
  }
  c.lastUsed = Date.now()
  return c
}

setInterval(() => {
  const cutoff = Date.now() - 30 * 60_000
  for (const [id, c] of conversations) if (c.lastUsed < cutoff) conversations.delete(id)
}, 5 * 60_000).unref()

/** Keeps history short and only the most recent images, so requests stay fast and cheap. */
function trimHistory(messages) {
  while (messages.length > HISTORY_TURNS * 2) messages.splice(0, 2)
  let images = 0
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i]
    if (m.role !== 'user' || !Array.isArray(m.content)) continue
    m.content = m.content.map(block => {
      if (block.type !== 'image') return block
      images++
      return images > KEEP_IMAGES ? { type: 'text', text: '[earlier camera frame omitted]' } : block
    })
  }
}

/** One user turn: text + optional images in, final spoken answer out. */
async function chatTurn(conv, { text, images = [], modePrompt, onProgress }) {
  const content = []
  for (const img of images) content.push({ type: 'image', source: { type: 'base64', media_type: img.mime ?? 'image/jpeg', data: img.base64 } })
  const prefix = modePrompt ? `[Mode instructions: ${modePrompt}]\n` : ''
  content.push({ type: 'text', text: prefix + (text || 'What am I looking at?') })

  const history = conv.messages
  const working = [...history, { role: 'user', content }]
  const tools = [...BUILTIN_TOOLS, ...mcpTools]
  if (tools.length) tools[tools.length - 1] = { ...tools[tools.length - 1], cache_control: { type: 'ephemeral' } }
  const toolCalls = []

  for (let round = 0; round < MAX_TOOL_ROUNDS; round++) {
    const response = await createMessage({
      apiKey: API_KEY,
      model: MODEL,
      maxTokens: MAX_TOKENS,
      system: [{ type: 'text', text: SYSTEM_PROMPT, cache_control: { type: 'ephemeral' } }],
      messages: working,
      tools,
    })
    const uses = (response.content ?? []).filter(b => b.type === 'tool_use')
    if (!uses.length || response.stop_reason !== 'tool_use') {
      const answer = (response.content ?? []).filter(b => b.type === 'text').map(b => b.text).join('\n').trim()
      history.push({ role: 'user', content }, { role: 'assistant', content: answer || '(no answer)' })
      trimHistory(history)
      return { text: answer, toolCalls }
    }
    working.push({ role: 'assistant', content: response.content })
    const results = []
    for (const use of uses) {
      try {
        const blocks = await runTool(use.name, use.input, { onProgress })
        toolCalls.push({ name: use.name, result: 'ok' })
        results.push({ type: 'tool_result', tool_use_id: use.id, content: blocks })
      } catch (err) {
        toolCalls.push({ name: use.name, result: { error: err.message } })
        results.push({ type: 'tool_result', tool_use_id: use.id, is_error: true, content: err.blocks ?? [{ type: 'text', text: err.message }] })
      }
    }
    working.push({ role: 'user', content: results })
  }
  return { text: 'I tried several tools but could not finish. Could you ask in a simpler way?', toolCalls }
}

// ── phone hub ─────────────────────────────────────────────────────────────

const hub = new PhoneHub({
  mode: 'gateway',
  port: PORT,
  bind: process.env.VISIONCLAUDE_BIND || '0.0.0.0',
  token: loadOrCreateToken(),
  claudeStatus: () => ({ connected: true, client: `Claude API · ${MODEL}` }),
  onMessage: async msg => {
    const conv = conversation(msg.client?.id ?? 'default')
    conv.queue = conv.queue.then(async () => {
      hub.sendThinking('Thinking…', msg.id)
      try {
        const { text } = await chatTurn(conv, {
          text: msg.text,
          images: msg.imageBase64 ? [{ base64: msg.imageBase64, mime: msg.imageMime }] : [],
          modePrompt: msg.modePrompt,
          onProgress: note => hub.sendThinking(note, msg.id),
        })
        await hub.sendReply({ text: text || 'Sorry, I have no answer for that.', replyTo: msg.id })
        log(`→ ${preview(text)}`)
      } catch (err) {
        log(`Claude API error: ${err.message}`)
        await hub.sendReply({ text: `Sorry, something went wrong talking to Claude: ${err.message}`, replyTo: msg.id })
      }
    })
    return { delivered: true }
  },
})

// Legacy REST endpoint used by the original iOS app's gateway mode.
hub.chatHandler = async body => {
  const id = String(body.conversation_id || nextId('c'))
  const conv = conversation(`rest:${id}`)
  const images = (Array.isArray(body.images) ? body.images : []).slice(0, 4).map(b64 => ({ base64: String(b64), mime: 'image/jpeg' }))
  const run = conv.queue.then(() => chatTurn(conv, { text: String(body.text ?? ''), images, modePrompt: body.mode_prompt }))
  conv.queue = run.catch(() => {})
  const { text, toolCalls } = await run
  return { text, tool_calls: toolCalls, conversation_id: id }
}

await connectMcpServers()
const started = await hub.start()
if (!started.ok) {
  log(`Could not start: ${started.error}`)
  process.exit(1)
}
log(`🚀 VisionClaude ${VERSION} gateway on port ${PORT} using ${MODEL}`)
log(`   Dashboard: http://localhost:${PORT}   Phone address: ${candidateAddresses()[0]?.address ?? '?'}:${PORT}`)
log(`   Tools: ${mcpTools.length} from MCP servers, ${BUILTIN_TOOLS.length} built in`)
if (!process.argv.includes('--no-open')) openBrowser(`http://localhost:${PORT}/`)

const shutdown = () => {
  hub.stop()
  for (const c of mcpClients) c.close()
  setTimeout(() => process.exit(0), 200)
}
process.on('SIGINT', shutdown)
process.on('SIGTERM', shutdown)
setInterval(() => pruneOldFiles(), 3600_000).unref()
