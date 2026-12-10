// Network helpers: picking the LAN address the phone should use, spotting WSL,
// and opening the dashboard in the default browser on any OS.

import { spawn } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { networkInterfaces, release } from 'node:os'

const VIRTUAL_IFACE = /(vethernet|wsl|hyper-?v|virtualbox|vbox|vmware|vmnet|docker|^br-|^veth|virbr|^lxc|^lxd|^podman|^cni|^flannel|^kube|npcap|loopback|bluetooth|^awdl|^llw|^anpi|^ap\d|^bridge\d)/i
const VPN_IFACE = /(tailscale|zerotier|^zt|wireguard|^wg\d|^tun|^tap|^utun|^ppp|nordlynx|openvpn|proton|mullvad|cisco|anyconnect|globalprotect|fortinet|pangp)/i
const LIKELY_LAN_IFACE = /(wi-?fi|wlan|^wlp|^wl|wireless|^en\d|^eth|ethernet|^enp|^eno|^ens|local area connection)/i

function isPrivateV4(ip) {
  const [a, b] = ip.split('.').map(Number)
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
}

function isCgnat(ip) {
  const [a, b] = ip.split('.').map(Number)
  return a === 100 && b >= 64 && b <= 127
}

/**
 * Lists IPv4 addresses a phone could use to reach this machine, best first.
 * @returns {{ address: string, iface: string, kind: 'lan'|'vpn'|'virtual'|'other', score: number }[]}
 */
export function candidateAddresses() {
  const out = []
  const ifaces = networkInterfaces()
  for (const [iface, addrs] of Object.entries(ifaces)) {
    for (const a of addrs ?? []) {
      const isV4 = a.family === 'IPv4' || a.family === 4
      if (!isV4 || a.internal) continue
      if (a.address.startsWith('169.254.')) continue
      let score = 0
      let kind = 'other'
      if (isPrivateV4(a.address)) {
        score += a.address.startsWith('192.168.') ? 30 : a.address.startsWith('10.') ? 25 : 20
        kind = 'lan'
      } else if (isCgnat(a.address)) {
        score += 5
        kind = 'vpn'
      }
      if (VIRTUAL_IFACE.test(iface)) {
        score -= 60
        kind = 'virtual'
      } else if (VPN_IFACE.test(iface)) {
        score -= 15
        kind = 'vpn'
      } else if (LIKELY_LAN_IFACE.test(iface)) {
        score += 10
      }
      out.push({ address: a.address, iface, kind, score })
    }
  }
  out.sort((x, y) => y.score - x.score)
  return out
}

export function preferredAddress() {
  return candidateAddresses()[0]?.address ?? null
}

/** True when running inside WSL, where a phone usually cannot reach the server directly. */
export function isWsl() {
  if (process.platform !== 'linux') return false
  if (process.env.WSL_DISTRO_NAME) return true
  if (/microsoft/i.test(release())) return true
  try {
    return existsSync('/proc/sys/fs/binfmt_misc/WSLInterop') || /microsoft/i.test(readFileSync('/proc/version', 'utf8'))
  } catch {
    return false
  }
}

/** Loopback check for a socket's remote address (handles IPv4-mapped IPv6). */
export function isLoopbackAddress(address) {
  if (!address) return false
  const a = address.replace(/^::ffff:/i, '')
  return a === '::1' || a === '127.0.0.1' || a.startsWith('127.')
}

/** Opens a URL in the default browser. Never throws; failures are ignored. */
export function openBrowser(url) {
  let command
  let args
  if (process.platform === 'win32') {
    // rundll32 avoids cmd.exe quoting rules entirely.
    command = 'rundll32'
    args = ['url.dll,FileProtocolHandler', url]
  } else if (process.platform === 'darwin') {
    command = 'open'
    args = [url]
  } else {
    command = 'xdg-open'
    args = [url]
  }
  try {
    const child = spawn(command, args, { stdio: 'ignore', detached: true, windowsHide: true })
    child.on('error', () => {})
    child.unref()
  } catch {
    /* no browser available (headless Linux) */
  }
}
