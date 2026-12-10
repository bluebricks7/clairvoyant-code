// End-to-end test of channel mode: this test plays both Claude Code (over stdio)
// and the phone (over WebSocket and HTTP).

import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { request as httpRequest } from 'node:http'
import { after, before, describe, it } from 'node:test'
import { connectPhone, fakeJpeg, freePort, SERVER_DIR, StdioPeer, tempHome, waitFor } from './helpers.mjs'

describe('channel mode', () => {
  let claude
  let phone
  let port
  let home
  let token
  let base

  before(async () => {
    port = await freePort()
    home = tempHome()
    base = `http://127.0.0.1:${port}`
    claude = new StdioPeer(join(SERVER_DIR, 'src', 'channel.mjs'), {
      VISIONCLAUDE_HOME: home,
      VISIONCLAUDE_PORT: String(port),
      VISIONCLAUDE_BIND: '127.0.0.1',
      VISIONCLAUDE_OPEN_DASHBOARD: '0',
      ELEVENLABS_API_KEY: '',
    })
  })

  after(async () => {
    phone?.close()
    await claude?.stop()
  })

  it('answers initialize like an MCP channel server', async () => {
    const init = await claude.request('initialize', {
      protocolVersion: '2025-06-18',
      capabilities: {},
      clientInfo: { name: 'claude-code', version: 'test' },
    })
    assert.equal(init.protocolVersion, '2025-06-18')
    assert.deepEqual(init.capabilities.experimental['claude/channel'], {})
    assert.deepEqual(init.capabilities.experimental['claude/channel/permission'], {})
    assert.ok(init.capabilities.tools)
    assert.equal(init.serverInfo.name, 'visionclaude')
    assert.match(init.instructions, /reply tool/)
    claude.notify('notifications/initialized', {})

    const unknownVersion = await claude.request('initialize', { protocolVersion: '1999-01-01', capabilities: {} })
    assert.equal(unknownVersion.protocolVersion, '2025-11-25')
  })

  it('lists the reply, edit_message and capture_frame tools', async () => {
    const { tools } = await claude.request('tools/list', {})
    assert.deepEqual(tools.map(t => t.name).sort(), ['capture_frame', 'edit_message', 'reply'])
    assert.ok(tools.every(t => t.inputSchema?.type === 'object'))
    await assert.rejects(claude.request('resources/list', {}), /Method not found/)
    assert.deepEqual(await claude.request('ping', {}), {})
  })

  it('serves health publicly and the token only locally', async () => {
    await waitFor(() => existsSync(join(home, '.channel-token')), 5000, 'token file')
    await waitFor(async () => (await fetch(`${base}/health`).catch(() => null))?.ok, 5000, 'http server')
    const health = await (await fetch(`${base}/health`)).json()
    assert.equal(health.status, 'ok')
    assert.equal(health.mode, 'channel')
    assert.equal(health.claude_connected, true)
    token = readFileSync(join(home, '.channel-token'), 'utf8').trim()
    const get = headers =>
      new Promise((resolve, reject) => {
        const req = httpRequest({ host: '127.0.0.1', port, path: '/token', headers }, res => {
          let body = ''
          res.on('data', c => (body += c))
          res.on('end', () => resolve({ status: res.statusCode, body }))
        })
        req.on('error', reject)
        req.end()
      })
    const ok = await get({ host: `localhost:${port}` })
    assert.equal(ok.status, 200)
    assert.equal(JSON.parse(ok.body).token, token)
    assert.equal((await get({ host: `localhost:${port}`, origin: `http://localhost:${port}` })).status, 200)
    assert.equal((await get({ host: `localhost:${port}`, origin: 'http://evil.example' })).status, 403)
    assert.equal((await get({ host: `evil.example:${port}` })).status, 403)
    const svg = await fetch(`${base}/api/pairing.svg`)
    assert.equal(svg.headers.get('content-type'), 'image/svg+xml')
    assert.match(await svg.text(), /^<svg/)
  })

  it('rejects phones without the token', async () => {
    await assert.rejects(connectPhone(`ws://127.0.0.1:${port}/ws?token=wrong`))
    const res = await fetch(`${base}/message`, { method: 'POST', body: '{}' })
    assert.equal(res.status, 401)
  })

  it('pushes a phone message with a photo into the session', async () => {
    phone = await connectPhone(`ws://127.0.0.1:${port}/ws?token=${token}`, {
      app: 'visionclaude-android',
      version: 'test',
      device: 'Test Phone',
      platform: 'android',
      features: ['split_audio', 'permission_relay', 'capture', 'ack'],
    })
    const status = await phone.next('status')
    assert.equal(status.status, 'connected')
    assert.equal(status.claude_connected, true)

    phone.send({
      type: 'message',
      id: 'a-1',
      text: 'What part is this?',
      source: 'android',
      image: fakeJpeg().toString('base64'),
      mode: 'mechanic',
      mode_name: 'Mechanic',
      mode_prompt: 'You are an expert mechanic.',
    })
    const event = await claude.notification('notifications/claude/channel', p => p.meta.message_id === 'a-1')
    assert.match(event.params.content, /What part is this\?/)
    assert.match(event.params.content, /\[Mode: Mechanic\. You are an expert mechanic\.\]/)
    assert.equal(event.params.meta.device, 'android')
    assert.equal(event.params.meta.mode, 'Mechanic')
    assert.ok(existsSync(event.params.meta.image_path), 'image saved to disk')
    for (const key of Object.keys(event.params.meta)) assert.match(key, /^[A-Za-z0-9_]+$/)
    assert.equal((await phone.next('ack', m => m.id === 'a-1')).delivered, true)

    // Same mode again: the mode prompt is not repeated.
    phone.send({ type: 'message', id: 'a-2', text: 'And this?', source: 'android', mode: 'mechanic', mode_name: 'Mechanic', mode_prompt: 'You are an expert mechanic.' })
    const second = await claude.notification('notifications/claude/channel', p => p.meta.message_id === 'a-2')
    assert.equal(second.params.content, 'And this?')
  })

  it('delivers reply tool calls to the phone', async () => {
    const result = await claude.request('tools/call', { name: 'reply', arguments: { text: 'That is an alternator.', reply_to: 'a-1' } })
    assert.match(result.content[0].text, /^sent /)
    const reply = await phone.next('reply', m => m.reply_to === 'a-1')
    assert.equal(reply.text, 'That is an alternator.')
    assert.equal(reply.audio, 'none')

    const edited = await claude.request('tools/call', { name: 'edit_message', arguments: { message_id: reply.id, text: 'That is the alternator.' } })
    assert.equal(edited.content[0].text, 'ok')
    const edit = await phone.next('reply', m => m.edit === true)
    assert.equal(edit.id, reply.id)
  })

  it('relays permission prompts to the phone and verdicts back', async () => {
    claude.notify('notifications/claude/channel/permission_request', {
      request_id: 'abcde',
      tool_name: 'Bash',
      description: 'List files',
      input_preview: '{"command":"ls"}',
    })
    const prompt = await phone.next('permission_request')
    assert.equal(prompt.request_id, 'abcde')
    assert.equal(prompt.tool_name, 'Bash')
    phone.send({ type: 'permission', request_id: 'abcde', behavior: 'allow' })
    const verdict = await claude.notification('notifications/claude/channel/permission')
    assert.deepEqual(verdict.params, { request_id: 'abcde', behavior: 'allow' })
    assert.equal((await phone.next('permission_resolved')).behavior, 'allow')

    // Typed "no fghij" also works, like the official channels.
    claude.notify('notifications/claude/channel/permission_request', { request_id: 'fghij', tool_name: 'Write', description: 'Write a file', input_preview: '{}' })
    await phone.next('permission_request', m => m.request_id === 'fghij')
    phone.send({ type: 'message', id: 'a-3', text: 'no FGHIJ', source: 'android' })
    const deny = await claude.notification('notifications/claude/channel/permission', p => p.request_id === 'fghij')
    assert.equal(deny.params.behavior, 'deny')
  })

  it('captures a fresh frame on request', async () => {
    const call = claude.request('tools/call', { name: 'capture_frame', arguments: { reason: 'Checking again' } }, 10000)
    const request = await phone.next('capture_request')
    phone.send({ type: 'capture_response', request_id: request.request_id, image: fakeJpeg(4096).toString('base64'), source: 'rayban' })
    const result = await call
    assert.equal(result.isError, undefined)
    assert.equal(result.content[0].type, 'image')
    assert.equal(result.content[0].mimeType, 'image/jpeg')
    assert.match(result.content[1].text, /rayban/)
  })

  it('accepts multipart uploads and text messages from the original iOS app', async () => {
    const form = new FormData()
    form.set('id', 'ios-1')
    form.set('text', 'Read this sign')
    form.set('source', 'iphone')
    form.set('image', new Blob([fakeJpeg(3000)], { type: 'image/jpeg' }), 'frame.jpg')
    const up = await fetch(`${base}/upload`, { method: 'POST', headers: { authorization: `Bearer ${token}` }, body: form })
    assert.equal(up.status, 204)
    const ev = await claude.notification('notifications/claude/channel', p => p.meta.message_id === 'ios-1')
    assert.equal(ev.params.meta.device, 'iphone')
    assert.ok(ev.params.meta.file_path)

    const msg = await fetch(`${base}/message?token=${token}`, { method: 'POST', body: JSON.stringify({ text: 'hello from curl', source: 'http', id: 'h-1' }) })
    assert.equal((await msg.json()).ok, true)
    await claude.notification('notifications/claude/channel', p => p.meta.message_id === 'h-1')
  })

  it('sends dashboard notices to the phone', async () => {
    const res = await fetch(`${base}/api/send`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ text: 'Dinner is ready' }) })
    assert.equal((await res.json()).delivered, 1)
    assert.equal((await phone.next('notice')).text, 'Dinner is ready')
  })

  it('never writes anything but JSON-RPC to stdout', () => {
    for (const m of claude.messages) assert.equal(m.jsonrpc, '2.0')
  })

  it('exits when Claude Code closes stdin', async () => {
    const exited = new Promise(r => claude.child.once('exit', r))
    claude.child.stdin.end()
    await exited
    assert.ok(true)
  })
})
