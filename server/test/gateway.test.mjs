// Gateway mode against a fake Claude API and a fake MCP server.

import assert from 'node:assert/strict'
import { readFileSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { join } from 'node:path'
import { after, before, describe, it } from 'node:test'
import { spawn } from 'node:child_process'
import { pathToFileURL } from 'node:url'
import { connectPhone, fakeJpeg, freePort, SERVER_DIR, tempHome, waitFor } from './helpers.mjs'

describe('gateway mode', () => {
  let api
  let apiRequests = []
  let gateway
  let gatewayLog = ''
  let port
  let home
  let phone

  before(async () => {
    home = tempHome()
    // Fake MCP server built on our own stdio JSON-RPC helper.
    const mcpScript = join(home, 'fake-mcp.mjs')
    writeFileSync(
      mcpScript,
      `import { StdioRpcServer } from ${JSON.stringify(pathToFileURL(join(SERVER_DIR, 'src', 'lib', 'mcp-stdio.mjs')).href)}
const rpc = new StdioRpcServer()
rpc.onRequest('initialize', () => ({ protocolVersion: '2025-06-18', capabilities: { tools: {} }, serverInfo: { name: 'fake', version: '1' } }))
rpc.onRequest('tools/list', () => ({ tools: [{ name: 'get_weather', description: 'Weather', inputSchema: { type: 'object', properties: { city: { type: 'string' } } } }] }))
rpc.onRequest('tools/call', p => ({ content: [{ type: 'text', text: 'Sunny in ' + p.arguments.city }] }))
rpc.on('close', () => process.exit(0))
rpc.start()
`,
    )
    const mcpConfig = join(home, 'mcp.json')
    writeFileSync(mcpConfig, JSON.stringify({ mcpServers: { 'fake-weather': { command: process.execPath, args: [mcpScript] } } }))

    // Fake Claude Messages API: first asks for the tool, then answers.
    api = createServer((req, res) => {
      let body = ''
      req.on('data', c => (body += c))
      req.on('end', () => {
        const parsed = JSON.parse(body)
        apiRequests.push({ headers: req.headers, body: parsed })
        const last = parsed.messages[parsed.messages.length - 1]
        const hasToolResult = Array.isArray(last.content) && last.content.some(b => b.type === 'tool_result')
        res.setHeader('content-type', 'application/json')
        if (!hasToolResult) {
          res.end(JSON.stringify({ id: 'm1', type: 'message', role: 'assistant', stop_reason: 'tool_use', content: [{ type: 'tool_use', id: 'tu1', name: 'fake-weather__get_weather', input: { city: 'Lombard' } }] }))
        } else {
          const result = last.content[0].content[0].text
          res.end(JSON.stringify({ id: 'm2', type: 'message', role: 'assistant', stop_reason: 'end_turn', content: [{ type: 'text', text: `It says: ${result}.` }] }))
        }
      })
    })
    await new Promise(r => api.listen(0, '127.0.0.1', r))

    port = await freePort()
    gateway = spawn(process.execPath, [join(SERVER_DIR, 'src', 'gateway.mjs'), '--no-open'], {
      env: {
        ...process.env,
        VISIONCLAUDE_HOME: home,
        VISIONCLAUDE_PORT: String(port),
        VISIONCLAUDE_BIND: '127.0.0.1',
        VISIONCLAUDE_MCP_CONFIG: mcpConfig,
        ANTHROPIC_API_KEY: 'test-key',
        ANTHROPIC_BASE_URL: `http://127.0.0.1:${api.address().port}`,
        ELEVENLABS_API_KEY: '',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    })
    gateway.stderr.on('data', c => (gatewayLog += c))
    await waitFor(() => /gateway on port/.test(gatewayLog), 10000, 'gateway start')
  })

  after(async () => {
    phone?.close()
    gateway?.kill()
    api?.close()
  })

  it('connects MCP servers and answers a phone message using a tool', async () => {
    assert.match(gatewayLog, /fake-weather: 1 tool/)
    const token = readFileSync(join(home, '.channel-token'), 'utf8').trim()
    phone = await connectPhone(`ws://127.0.0.1:${port}/ws?token=${token}`, { app: 'visionclaude-android', features: ['split_audio', 'ack'] })
    phone.send({ type: 'message', id: 'g-1', text: 'Is it sunny?', source: 'android', image: fakeJpeg().toString('base64') })
    const reply = await phone.next('reply', m => m.reply_to === 'g-1', 10000)
    assert.equal(reply.text, 'It says: Sunny in Lombard.')

    const first = apiRequests[0]
    assert.equal(first.headers['x-api-key'], 'test-key')
    assert.equal(first.headers['anthropic-version'], '2023-06-01')
    assert.equal(first.body.model, 'claude-sonnet-5-5')
    const user = first.body.messages.at(-1)
    assert.equal(user.content[0].type, 'image')
    assert.equal(user.content[0].source.media_type, 'image/jpeg')
    assert.ok(first.body.tools.some(t => t.name === 'fake-weather__get_weather'))
    assert.ok(first.body.tools.some(t => t.name === 'capture_frame'))
    assert.ok(phone.received.some(m => m.type === 'thinking'))
  })

  it('keeps the legacy POST /chat endpoint working', async () => {
    const token = readFileSync(join(home, '.channel-token'), 'utf8').trim()
    const res = await fetch(`http://127.0.0.1:${port}/chat`, {
      method: 'POST',
      headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' },
      body: JSON.stringify({ text: 'Weather?', images: [] }),
    })
    const body = await res.json()
    assert.equal(body.text, 'It says: Sunny in Lombard.')
    assert.ok(body.conversation_id)
    assert.equal(body.tool_calls[0].name, 'fake-weather__get_weather')
  })
})
