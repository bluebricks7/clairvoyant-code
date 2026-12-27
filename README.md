# Clairvoyant

**Let Claude see the world through your eyes, from an Android phone or Meta Ray-Ban glasses, with a Windows or Linux computer. No Mac needed.**

This is an Android + Windows/Linux port of [VisionClaude](https://github.com/mrdulasolutions/visionclaude) (iPhone + macOS). You talk, the phone sends what you said plus a camera photo to the computer, and your running **Claude Code** session answers out loud. Claude can use every MCP tool and skill you already have in Claude Code.

```
Android phone / Ray-Ban glasses ──Wi-Fi──▶ Clairvoyant server ──stdio──▶ Claude Code
  camera, mic, speaker                     (Windows / Linux / macOS)       your MCP tools + skills
        ▲                                                                        │
        └──────────── spoken reply, approval prompts, "take another look" ◀─────┘
```

> **Status:** v1.0.0 builds and passes its tests, but has not yet been run on a real phone or real glasses. If you try it, [FIRST-RUN.md](docs/FIRST-RUN.md) walks through it one link at a time, and the [roadmap](docs/ROADMAP.md) says what comes next.

## What you get

- **Android app** (Kotlin, Jetpack Compose): phone camera (CameraX), on-device speech recognition, spoken replies, hands-free conversation loop, tap to interrupt, specialist modes (Mechanic, HVAC, Electrician…), QR/barcode detection, and a foreground service so it keeps working with the screen off.
- **Meta Ray-Ban support** through Meta's official [Wearables Device Access Toolkit](https://github.com/facebook/meta-wearables-dat-android) 1.1.1 for Android (the `glasses` build of the app).
- **Server for Windows, Linux and macOS**. It is plain Node.js with **zero npm dependencies**, so there is nothing to `npm install`. It runs as a Claude Code **channel**, as a standalone **gateway** (Claude API key only), or in **echo** mode for testing.
- **Scan to pair.** The dashboard on the computer shows a QR code; point the app's camera at it. No typing IP addresses or 32-character tokens on a phone.
- **Approve Claude's actions by voice.** When Claude Code asks permission (run a command, edit a file…), the prompt is relayed to the phone; say "yes" or "no", or tap.
- **Claude can look again.** A `capture_frame` tool lets Claude take a fresh photo through your camera mid-task.
- Optional **ElevenLabs** voice, configured from the dashboard. The key stays on your computer.
- Works with the original VisionClaude **iPhone app** too: the server speaks the same protocol.

## Requirements

| | |
|---|---|
| Computer | Windows 10/11, Linux, or macOS, with **Node.js 20+** (22 LTS recommended) |
| Claude Code | v2.1.80 or newer (channels), signed in. Team/Enterprise orgs must allow channels |
| Phone | Android 8.0+ (standard build) or Android 12+ (glasses build), on the same Wi-Fi as the computer |
| Glasses (optional) | Ray-Ban Meta or other Meta AI glasses, the Meta AI app, Developer Mode on (see [docs/GLASSES.md](docs/GLASSES.md)) |

## Quick start: Windows

1. **Install Node.js and Claude Code** (PowerShell):
   ```powershell
   winget install OpenJS.NodeJS.LTS
   irm https://claude.ai/install.ps1 | iex
   ```
   Open a new terminal afterwards and sign in once with `claude`.
2. **Get this project**: `git clone https://github.com/bluebricks7/clairvoyant-code`, or on GitHub choose **Code → Download ZIP** and extract it. Then run setup. You can double-click `scripts\setup.cmd`, or:
   ```powershell
   .\scripts\setup.cmd
   ```
   Setup registers the channel for this folder (`.mcp.json` and `.claude\settings.local.json`), offers to open Windows Firewall for your phone, and checks your network.
3. **Start Claude Code with the channel** (double-click `scripts\start.cmd`, or):
   ```powershell
   .\scripts\start.cmd          # asks before risky actions (prompts also go to your phone)
   .\scripts\start.cmd auto     # Claude Code auto mode
   ```
   Confirm the development-channel prompt with **"I am using this for local development"**. The dashboard opens at <http://localhost:18790>.
4. **Install the app** on your phone (see [Get the Android app](#get-the-android-app)), open it, allow camera and microphone, and **point it at the QR code** on the dashboard.
5. Say **"What am I looking at?"**

First time? [docs/FIRST-RUN.md](docs/FIRST-RUN.md) checks each link in order, starting with `scripts\phone-sim.cmd --check`, which tells you whether Claude Code is listening before you pick up the phone.

## Quick start: Linux or macOS

```bash
# Node 20+ and Claude Code: curl -fsSL https://claude.ai/install.sh | bash
git clone https://github.com/bluebricks7/clairvoyant-code && cd clairvoyant-code
./scripts/setup.sh
./scripts/start.sh          # or: ./scripts/start.sh auto
```
Then open <http://localhost:18790>, scan the QR code with the app, and start talking.

## Get the Android app

There are two builds of the same app:

| APK | Use it for |
|---|---|
| `Clairvoyant-standard.apk` | Phone camera only. Android 8.0+. No Meta SDK. |
| `Clairvoyant-glasses.apk` | Everything in standard, plus Meta Ray-Ban glasses. Android 12+. |

**Download:** open the [latest release](https://github.com/bluebricks7/clairvoyant-code/releases/latest) on your phone and tap the APK you want. Android asks you to allow "Install unknown apps" for your browser the first time. Every push also builds both APKs in GitHub Actions (**Actions → Android → Clairvoyant-apks**, GitHub sign-in needed). To publish a new version, create a release on GitHub with a tag such as `v1.1.0`, and the build attaches both APKs to it.

**Build it yourself:** open the `android/` folder in Android Studio and choose the build variant (`standardDebug` or `glassesDebug`), or from a terminal:

```bash
cd android
./gradlew assembleStandardDebug     # or: assembleGlassesDebug   (Windows: gradlew.bat ...)
# APK: android/app/build/outputs/apk/<standard|glasses>/debug/
adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
```
Both builds are signed with the shared debug key in `android/keystore/`, so newer APKs install over older ones.

## Using it

- **Talk:** tap the mic, speak, pause. With **Hands-free** on, say **"Hey Claude"**, wait for the beep, then ask; after the answer you can ask one follow-up without the phrase, or say "thanks" to finish. The phrase is recognized on the phone, offline (it downloads a 40 MB speech model once). Prefer the older style? Settings → Voice → *Start talking with* → *Always listening*. Tap the mic while Claude is talking to interrupt.
- **Photos:** by default every message carries a camera photo. In Settings you can switch to *When it sounds visual* or *Never*. The camera button sends just a photo.
- **Modes:** the chips under the camera add expert instructions (Mechanic, HVAC, Plumber, Electrician, QR Scanner, Inventory, Safety, Documents) and their quick questions. You can add your own in Settings.
- **Approvals:** when Claude Code needs permission, the app reads the request aloud and shows Approve/Deny. Say "yes" or "no", or tap. The dashboard can answer too.
- **Glasses:** switch the camera (top right) to *Glasses*. Setup is in [docs/GLASSES.md](docs/GLASSES.md).
- **Dashboard** (<http://localhost:18790>): pairing QR, connected phones, pending approvals, live activity, "say something on the phone", ElevenLabs voice picker.

### How much should Claude be allowed to do?

`start.cmd` / `start.sh` take a mode:

| Mode | What happens |
|---|---|
| `ask` (default) | Claude Code asks before risky actions; you answer by voice, tap, dashboard or terminal. |
| `auto` | Claude Code's auto mode: a safety classifier approves routine actions and asks about the rest. |
| `bypass` | No prompts at all (`--dangerously-skip-permissions`). Only in a folder you trust, while you watch. |

Setup pre-approves only Clairvoyant's own tools (`reply`, `edit_message`, `capture_frame`) and reading the photos it saves, so replies never need approval.

## Other modes

**Gateway (no Claude Code):** uses the Claude API directly with your key, and connects to your MCP servers from `server/mcp-servers.json` (or Claude Desktop's config).
```bash
cd server
cp .env.example .env    # put ANTHROPIC_API_KEY=... in it
npm run gateway
```

**Echo test (no Claude):** checks the phone ↔ computer link. Every message is answered with "I heard: …".
```bash
npm run echo            # Windows: scripts\echo-test.cmd
```

**Phone simulator (no phone):** plays the phone from your computer's terminal, against any of the modes above. `--check` reports whether the server is up and Claude Code is attached; `--photo <file>` sends a picture with every message; Claude's approval prompts appear as `Allow? (y/n)`.
```bash
npm run phone-sim -- --check          # Windows: scripts\phone-sim.cmd --check
npm run phone-sim -- --photo desk.jpg # then type "What am I looking at?"
```

**Doctor:** `npm run doctor` (in `server/`) checks Node, Claude Code, the port, your network addresses, WSL and the firewall, and tells you what to fix.

## Security

- Phones must present the pairing token (128-bit, random, stored at `~/.claude/channels/clairvoyant/.channel-token`). **New token** on the dashboard revokes all paired phones.
- The token, QR code and settings endpoints answer only browsers and tools on the computer itself (checked by socket address, `Host` and `Origin`, which blocks DNS-rebinding and cross-site requests).
- Camera photos are saved under `~/.claude/channels/clairvoyant/inbox` and deleted after 24 hours (`CLAIRVOYANT_RETENTION_HOURS`).
- Traffic on your LAN is plain HTTP/WebSocket, like the original. Use it on networks you trust, or tunnel it (for example with Tailscale).
- A paired phone can send instructions to your Claude Code session, so treat the token like a password.

## Troubleshooting

Most problems are Windows Firewall, a Wi-Fi network marked *Public*, a phone on a guest network, or Claude Code started without the channel flag. See [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) and run `npm run doctor`.

## Project layout

```
server/            Node.js server (no dependencies)
  src/channel.mjs    Claude Code channel (MCP over stdio) + phone hub
  src/gateway.mjs    standalone mode using the Claude API
  src/echo.mjs       link test
  src/phone-sim.mjs  plays the phone from a terminal
  src/hub.mjs        HTTP + WebSocket server, dashboard API, pairing, permission relay
  src/lib/           WebSocket, MCP, QR code, TTS, network helpers
  public/            dashboard
  test/              38 tests: npm test
android/           Android app (Kotlin + Compose)
  app/src/main       app code
  app/src/glasses    Meta Ray-Ban support (Wearables Device Access Toolkit)
  app/src/standard   stub for the phone-only build
scripts/           setup/start for Windows (.ps1/.cmd) and Linux/macOS (.sh)
docs/              first run, architecture, roadmap, glasses, protocol, troubleshooting
```

## Credits and license

MIT licensed. Based on [VisionClaude](https://github.com/mrdulasolutions/visionclaude) by MR Dula Solutions (MIT): the overall design, the channel protocol, the dashboard idea and the built-in modes come from it.

Not affiliated with, endorsed by, or connected to Anthropic, Meta or ElevenLabs. Claude is a trademark of Anthropic. Meta, Ray-Ban and the Wearables Device Access Toolkit are trademarks of Meta Platforms, Inc. By building the glasses version you agree to the [Meta Wearables Developer Terms](https://wearables.developer.meta.com/terms) and [Acceptable Use Policy](https://wearables.developer.meta.com/acceptable-use-policy).
