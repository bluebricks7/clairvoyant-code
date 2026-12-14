// The test phone (src/phone-sim.mjs) against the echo server and the channel server.

import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { after, before, describe, it } from 'node:test'
import { fakeJpeg, freePort, SERVER_DIR, StdioPeer, tempHome } from './helpers.mjs'
import { loadPhoto, parseArgs } from '../src/phone-sim.mjs'

const hasClient = typeof WebSocket === 'function'
const TEST_PHONE = join(SERVER_DIR, 'src', 'phone-sim.mjs')

function run(args, env, input) {
  return new Promise(resolve => {
    const child = spawn(process.execPath, [TEST_PHONE, ...args], { env: { ...process.env, ...env } })
    let stdout = ''
    child.stdout.on('data', d => (stdout += d))
    child.stderr.on('data', d => (stdout += d))
    if (input) child.stdin.end(input)
    child.on('exit', code => resolve({ code, stdout }))
  })
}

async function waitHealthy(port) {
  for (let i = 0; i < 100; i++) {
    try {
      const r = await fetch(`http://127.0.0.1:${port}/health`)
      if (r.ok) return
    } catch {}
    await new Promise(r => setTimeout(r, 50))
  }
  throw new Error('server did not start')
}

describe('test phone: options', () => {
  it('parses its options', () => {
    const o = parseArgs(['--say', 'hi', '--photo', 'a.jpg', '--port', '1234', '--check', '--deny'])
    assert.equal(o.say, 'hi')
    assert.equal(o.photo, 'a.jpg')
    assert.equal(o.port, 1234)
    assert.equal(o.check, true)
    assert.equal(o.deny, true)
    assert.throws(() => parseArgs(['--bogus']), /unknown option/)
    assert.throws(() => parseArgs(['--say']), /needs a value/)
  })

  it('accepts JPEG and PNG photos only', () => {
    const dir = tempHome()
    const jpg = join(dir, 'a.jpg')
    const txt = join(dir, 'a.txt')
    writeFileSync(jpg, fakeJpeg(100))
    writeFileSync(txt, 'hello')
    assert.equal(Buffer.from(loadPhoto(jpg), 'base64').length, 100)
    assert.throws(() => loadPhoto(txt), /not a JPEG or PNG/)
    assert.throws(() => loadPhoto(join(dir, 'missing.jpg')), /not found/)
  })
})

describe('test phone: echo server', { skip: !hasClient }, () => {
  let server
  let port
  let home
  const env = () => ({ CLAIRVOYANT_HOME: home, CLAIRVOYANT_PORT: String(port) })

  before(async () => {
    port = await freePort()
    home = tempHome()
    server = spawn(process.execPath, [join(SERVER_DIR, 'src', 'echo.mjs'), '--no-open'], {
      env: { ...process.env, ...env(), CLAIRVOYANT_BIND: '127.0.0.1', ELEVENLABS_API_KEY: '' },
      stdio: 'ignore',
    })
    await waitHealthy(port)
  })

  after(() => server?.kill())

  it('--check connects and exits 0', async () => {
    const r = await run(['--check'], env())
    assert.equal(r.code, 0, r.stdout)
    assert.match(r.stdout, /Connected to .* \(echo mode\)/)
  })

  it('--say sends a message with a photo and prints the reply', async () => {
    const photo = join(home, 'p.jpg')
    writeFileSync(photo, fakeJpeg(4096))
    const r = await run(['--say', 'what is this', '--photo', photo, '--mode', 'Mechanic', '--timeout', '10'], env())
    assert.equal(r.code, 0, r.stdout)
    assert.match(r.stdout, /Claude: I heard: what is this\. I also got a 4 kilobyte photo\. Mode is Mechanic\./)
  })

  it('reports a wrong token plainly', async () => {
    const r = await run(['--check', '--token', 'not-the-token'], env())
    assert.equal(r.code, 1)
    assert.match(r.stdout, /refused the pairing token/)
  })

  it('reports when no server is running', async () => {
    const r = await run(['--check', '--port', String(await freePort())], env())
    assert.equal(r.code, 1)
    assert.match(r.stdout, /Nothing answered/)
  })
})

describe('test phone: channel server without Claude Code attached', { skip: !hasClient }, () => {
  let claude
  let port
  let home

  before(async () => {
    port = await freePort()
    home = tempHome()
    claude = new StdioPeer(join(SERVER_DIR, 'src', 'channel.mjs'), {
      CLAIRVOYANT_HOME: home,
      CLAIRVOYANT_PORT: String(port),
      CLAIRVOYANT_BIND: '127.0.0.1',
      CLAIRVOYANT_OPEN_DASHBOARD: '0',
      ELEVENLABS_API_KEY: '',
    })
    await waitHealthy(port)
  })

  after(async () => claude?.stop())

  it('--check says Claude Code is not connected and exits 1', async () => {
    const r = await run(['--check'], { CLAIRVOYANT_HOME: home, CLAIRVOYANT_PORT: String(port) })
    assert.equal(r.code, 1, r.stdout)
    assert.match(r.stdout, /Claude Code NOT connected/)
  })
})
