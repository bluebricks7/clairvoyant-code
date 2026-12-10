#!/usr/bin/env node
// Checks this computer for everything VisionClaude needs and prints fixes.
//   node src/doctor.mjs      (or: npm run doctor)

import { execFileSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import { createServer } from 'node:net'
import { join } from 'node:path'
import { ENV_FILE, envInt, loadEnvFiles, loadOrCreateToken, SERVER_DIR, STATE_DIR, VERSION } from './config.mjs'
import { candidateAddresses, isWsl } from './lib/net.mjs'

loadEnvFiles()
const PORT = envInt('VISIONCLAUDE_PORT', 18790)
const ok = s => `  ✓ ${s}`
const warn = s => `  ! ${s}`
const lines = [`VisionClaude doctor (server ${VERSION}) on ${process.platform}`, '']

const major = Number(process.versions.node.split('.')[0])
lines.push(major >= 20 ? ok(`Node.js ${process.version}`) : warn(`Node.js ${process.version} is too old; install Node 20 or newer`))

function which(cmd) {
  try {
    const out = execFileSync(process.platform === 'win32' ? 'where' : 'which', [cmd], { stdio: ['ignore', 'pipe', 'ignore'] })
    return out.toString().split(/\r?\n/)[0].trim()
  } catch {
    return null
  }
}

const claudePath = which('claude')
if (claudePath) {
  let version = ''
  try {
    version = execFileSync(claudePath, ['--version'], { stdio: ['ignore', 'pipe', 'ignore'], shell: process.platform === 'win32', timeout: 15000 })
      .toString()
      .trim()
  } catch {
    /* ignore */
  }
  lines.push(ok(`Claude Code found: ${version || claudePath}`))
} else {
  lines.push(
    warn(
      process.platform === 'win32'
        ? 'Claude Code not found. Install: irm https://claude.ai/install.ps1 | iex   (PowerShell)'
        : 'Claude Code not found. Install: curl -fsSL https://claude.ai/install.sh | bash',
    ),
  )
}

const repoRoot = join(SERVER_DIR, '..')
lines.push(
  existsSync(join(repoRoot, '.mcp.json'))
    ? ok('.mcp.json exists in the project folder')
    : warn(`No .mcp.json yet. Run the setup script in ${join(repoRoot, 'scripts')}`),
)

const portFree = await new Promise(resolve => {
  const srv = createServer()
  srv.once('error', () => resolve(false))
  srv.listen(PORT, '0.0.0.0', () => srv.close(() => resolve(true)))
})
lines.push(
  portFree
    ? ok(`Port ${PORT} is free`)
    : warn(
        `Port ${PORT} is busy (VisionClaude may already be running). ` +
          (process.platform === 'win32'
            ? `Find it: Get-NetTCPConnection -LocalPort ${PORT} | Select OwningProcess`
            : `Find it: lsof -i :${PORT}  or  ss -ltnp | grep ${PORT}`),
      ),
)

const addrs = candidateAddresses()
if (!addrs.length) lines.push(warn('No network address found. Connect this computer to Wi-Fi or Ethernet.'))
for (const a of addrs) lines.push(`    ${a === addrs[0] ? '→' : ' '} ${a.address.padEnd(16)} ${a.iface} (${a.kind})`)
if (addrs[0]) lines.push(ok(`Your phone should use ${addrs[0].address}:${PORT}`))

if (isWsl()) {
  lines.push(
    warn(
      'Running inside WSL. A phone usually cannot reach WSL directly. Either run the server with Windows Node.js, ' +
        'or turn on mirrored networking: add "[wsl2]\\nnetworkingMode=mirrored" to %UserProfile%\\.wslconfig, then run "wsl --shutdown".',
    ),
  )
}

if (process.platform === 'win32') {
  lines.push(
    '  i Windows Firewall must allow inbound TCP ' + PORT + ' on your Private network. As administrator:',
    `      New-NetFirewallRule -DisplayName "VisionClaude" -Direction Inbound -Protocol TCP -LocalPort ${PORT} -Action Allow -Profile Private`,
    '    Also make sure your Wi-Fi network is set to "Private", not "Public".',
  )
} else if (process.platform === 'linux') {
  lines.push(`  i If a firewall is on: sudo ufw allow ${PORT}/tcp   (or: sudo firewall-cmd --add-port=${PORT}/tcp --permanent && sudo firewall-cmd --reload)`)
}

lines.push(ok(`State folder: ${STATE_DIR}`))
lines.push(existsSync(ENV_FILE) ? ok(`Settings file: ${ENV_FILE}`) : `  i No ${ENV_FILE} yet (only needed for ElevenLabs or gateway mode)`)
lines.push(process.env.ELEVENLABS_API_KEY ? ok('ElevenLabs voice configured') : '  i ElevenLabs not set; the phone will use its own voice')
const token = loadOrCreateToken()
lines.push(ok(`Pairing token: ${token.slice(0, 4)}…${token.slice(-4)} (full token and QR code on the dashboard)`))
lines.push('', `Dashboard: http://localhost:${PORT}  (opens when Claude Code starts the channel, or run: npm run echo)`)

process.stdout.write(lines.join('\n') + '\n')
