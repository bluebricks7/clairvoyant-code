# Architecture

Clairvoyant has two programs: an **Android app** that sees, listens and speaks, and a **Node.js server** on your computer that hands what the app saw and heard to Claude. Nothing in either needs a Mac.

```
┌──────────── Android phone ─────────────┐        ┌──────────── Windows / Linux / macOS ─────────────┐
│                                         │        │                                                   │
│  Ray-Ban glasses ─(Meta DAT, BT)─┐      │  Wi-Fi │   hub.mjs  HTTP + WebSocket :18790                │
│  Phone camera (CameraX) ─────────┤      │ ws://  │     pairing token, dashboard, photo inbox,        │
│                                  ▼      │ ─────▶ │     permission relay, ElevenLabs TTS              │
│  SpeechInput ─▶ SessionController ─▶ ChannelClient │        │          │                                 │
│  SpeechOutput ◀─┘   (state, modes,      │ ◀───── │          ▼  one of:                                │
│                      approvals)         │        │   channel.mjs ─stdio MCP─▶ Claude Code (your tools)│
│  SessionService keeps it alive          │        │   gateway.mjs ─HTTPS────▶ Claude API + MCP servers │
│  with the screen off                    │        │   echo.mjs    (link test, no Claude)               │
└─────────────────────────────────────────┘        └───────────────────────────────────────────────────┘
```

## One question, end to end

1. The user speaks. `SpeechInput` (Android's recognizer) turns it into text; `VoiceCommands` catches "stop listening", "yes", "no".
2. `SessionController` takes a photo from the active camera (the phone camera, the current frame of the glasses' live view, or a still photo from the glasses) and adds the active mode's instructions.
3. `ChannelClient` sends `{type:"message", text, image, mode…}` over the WebSocket. The server answers `ack` once Claude has it.
4. `hub.mjs` saves the photo to `~/.claude/channels/clairvoyant/inbox` and calls the mode's handler:
   - **channel**: `channel.mjs` pushes a `notifications/claude/channel` event into the running Claude Code session, with the photo's path. Claude reads the photo, uses any MCP tools, and calls the `reply` tool.
   - **gateway**: `gateway.mjs` calls the Claude API directly with the photo and the tools of the MCP servers in `mcp-servers.json`.
5. The reply goes back as `reply` (text first, then `audio` when ElevenLabs is on). `SpeechOutput` speaks it, through the glasses when they are the audio device.
6. If Claude Code needs approval, the server forwards a `permission_request`; the app reads it aloud and sends `permission` with `allow`/`deny`. The dashboard and terminal can answer too; the first answer wins.
7. If Claude calls `capture_frame`, the server sends `capture_request` and the app returns a fresh photo.

The full message list is in [PROTOCOL.md](PROTOCOL.md). It is a superset of VisionClaude's, so the original iPhone app works with this server.

## Where things live

| Part | Files | Notes |
|---|---|---|
| Phone ↔ server hub | `server/src/hub.mjs`, `lib/websocket.mjs` | Own WebSocket code, so there is no `npm install`. Token checked on every request; dashboard endpoints answer only this computer. |
| Claude Code link | `server/src/channel.mjs`, `lib/mcp-stdio.mjs` | MCP over stdio with the `claude/channel` and `claude/channel/permission` capabilities. |
| Claude API link | `server/src/gateway.mjs`, `lib/anthropic.mjs`, `lib/mcp-client.mjs` | For people without Claude Code. |
| Tools for testing | `server/src/echo.mjs`, `server/src/phone-sim.mjs`, `server/src/doctor.mjs` | Echo stands in for Claude, phone-sim stands in for the phone, doctor checks the computer. |
| App state and flow | `android/…/session/SessionController.kt` | One controller owns connection, listening, speaking, approvals and the active camera. |
| Network | `android/…/net/ChannelClient.kt` | OkHttp WebSocket with reconnect; pairing from the `clairvoyant://pair` QR link. |
| Glasses | `android/app/src/glasses/…` | Only in the `glasses` build. The `standard` build has a stub, so it needs no Meta SDK and runs on Android 8. |
| Background | `android/…/service/SessionService.kt` | Foreground service (microphone, connected device) so it works with the screen off. |

## Design choices worth keeping

- **The computer does the thinking, the phone does the senses.** Your MCP tools, skills and files stay on your computer, and the phone holds no API key.
- **No dependencies on the server.** Plain Node 20+, so Windows setup is "install Node, run a script".
- **Two app builds.** The Meta SDK needs Android 12; keeping it out of `standard` keeps older phones working.
- **Pairing by QR.** Nobody types a 32-character token on a phone.
