# Troubleshooting

Start with the doctor. It checks Node, Claude Code, the port, your network addresses, WSL and the firewall:

```bash
cd server && npm run doctor
```

## The phone cannot connect

1. **Same network.** Phone and computer must be on the same Wi-Fi/LAN. Guest networks and "AP isolation" block devices from reaching each other.
2. **Right address.** The dashboard lists every address of the computer; pick the one on your Wi-Fi or Ethernet (usually `192.168.x.x` or `10.x.x.x`) and scan the QR code again. VPN, Docker, Hyper-V and WSL adapters are not reachable from the phone.
3. **Windows Firewall.** Run `scripts\setup.cmd` and let it add the rule, or in an administrator PowerShell:
   ```powershell
   New-NetFirewallRule -DisplayName "Clairvoyant (18790)" -Direction Inbound -Protocol TCP -LocalPort 18790 -Action Allow -Profile Private
   ```
4. **Network marked Public (Windows).** Windows blocks incoming connections on Public networks. Settings → Network & internet → your Wi-Fi → Network profile type → **Private**, or:
   ```powershell
   Set-NetConnectionProfile -InterfaceAlias "Wi-Fi" -NetworkCategory Private
   ```
5. **Linux firewall.** `sudo ufw allow 18790/tcp`, or `sudo firewall-cmd --add-port=18790/tcp --permanent && sudo firewall-cmd --reload`.
6. **Test from the phone's browser:** open `http://<computer-ip>:18790/health`. If you see `{"status":"ok"…}`, the network is fine and only pairing remains.
7. **Test without Claude:** `npm run echo` (or `scripts\echo-test.cmd`) answers every message with "I heard: …".

## Running Claude Code inside WSL

A phone usually cannot reach a server inside WSL 2. Either:
- install Node.js and Claude Code on Windows itself and run `scripts\start.cmd` (simplest), or
- turn on mirrored networking: create `%UserProfile%\.wslconfig` with
  ```ini
  [wsl2]
  networkingMode=mirrored
  ```
  then run `wsl --shutdown` and start again. You may also need the Hyper-V firewall rule: `Set-NetFirewallHyperVVMSetting -Name '{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}' -DefaultInboundAction Allow` (admin PowerShell).

## Connected, but Claude never answers

- First rule out the phone: `scripts\phone-sim.cmd --check` (Linux: `./scripts/phone-sim.sh --check`). If it says *Claude Code NOT connected*, the problem is on the computer, so the points below apply.
- Claude Code must be started **with the channel flag**: `scripts\start.cmd` / `./scripts/start.sh`, or `claude --dangerously-load-development-channels server:clairvoyant`. A normal `claude` session starts the server (so the phone connects) but ignores its messages.
- Start it **in the project folder** (where `.mcp.json` is).
- Accept the three startup prompts: trust the folder, use the `clairvoyant` MCP server, and "I am using this for local development".
- Look at the terminal: if Claude Code is waiting on a permission prompt, answer it there or on the phone.
- Team/Enterprise plans: an admin must enable channels for your organization.
- Run `/mcp` inside Claude Code; `clairvoyant` should be connected. For details: `claude --debug --dangerously-load-development-channels server:clairvoyant`, and the server log at `~/.claude/channels/clairvoyant/server.log`.

## "Port 18790 is already in use"

Another Claude Code session (or an echo/gateway server) already owns the port; only one can talk to the phone. Close it, or give this one a different port with `scripts\setup.ps1 -Port 18800` / `./scripts/setup.sh 18800` and pair again.

Find the process: Windows `Get-NetTCPConnection -LocalPort 18790 | Select OwningProcess`, Linux `ss -ltnp | grep 18790`, macOS `lsof -i :18790`.

## Speech recognition

- The app uses Android's speech recognizer (usually Google's). If it says it needs the internet, either stay online or download offline speech: Google app → Settings → Voice → Offline speech recognition.
- "No speech recognizer on this phone": install or enable the Google app (or another recognition service).
- Set the language in Settings → Voice (for example `en-US`, `es-ES`); blank uses the phone's language.
- If it keeps stopping in hands-free mode with nothing said, it pauses after about a minute of silence; tap the mic to resume.

## With the screen off

While connected, the app runs a foreground service (the "Clairvoyant is listening" notification), which Android requires for the microphone in the background. Allow notifications for it. Some phones (Samsung, Xiaomi, OnePlus…) also kill background apps aggressively: set Clairvoyant's battery usage to **Unrestricted**. Or turn on *Keep screen on while connected*.

## Voice replies

- No sound: check media volume; with Bluetooth glasses, check the output device.
- ElevenLabs: paste the key on the dashboard; the voice list appears when the key works. Without a key, the phone's own voice is used.
- Turn *Use the computer's ElevenLabs voice* off in the app to always use the phone voice.
