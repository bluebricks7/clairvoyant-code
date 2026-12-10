#!/usr/bin/env node
// Echo test mode: checks the phone ↔ computer link without Claude.
// Every message is answered with "I heard: …" (and the photo size, if any).
//   node src/echo.mjs        (or: npm run echo)

import { envInt, ensureDirs, loadEnvFiles, loadOrCreateToken } from './config.mjs'
import { PhoneHub } from './hub.mjs'
import { log } from './log.mjs'
import { candidateAddresses, openBrowser } from './lib/net.mjs'

loadEnvFiles()
ensureDirs()
const PORT = envInt('VISIONCLAUDE_PORT', 18790)

const hub = new PhoneHub({
  mode: 'echo',
  port: PORT,
  bind: process.env.VISIONCLAUDE_BIND || '0.0.0.0',
  token: loadOrCreateToken(),
  claudeStatus: () => ({ connected: false, client: 'echo test' }),
  onMessage: async msg => {
    const parts = [`I heard: ${msg.text || 'nothing'}.`]
    if (msg.imagePath) parts.push(`I also got a ${Math.round(Buffer.byteLength(msg.imageBase64 ?? '', 'base64') / 1024)} kilobyte photo.`)
    if (msg.modeName || msg.mode) parts.push(`Mode is ${msg.modeName ?? msg.mode}.`)
    setTimeout(() => hub.sendReply({ text: parts.join(' '), replyTo: msg.id }), 400)
    return { delivered: true }
  },
  onPermissionVerdict: () => true,
})

const started = await hub.start()
if (!started.ok) {
  log(`Could not start: ${started.error}`)
  process.exit(1)
}
log(`Echo test server on port ${PORT}. Dashboard: http://localhost:${PORT}`)
log(`Phone address: ${candidateAddresses()[0]?.address ?? '(no LAN address found)'}:${PORT}`)
log('Press Ctrl+C to stop.')
if (!process.argv.includes('--no-open')) openBrowser(`http://localhost:${PORT}/`)

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    hub.stop()
    process.exit(0)
  })
}
