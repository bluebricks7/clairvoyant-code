# Phone ↔ server protocol

The server listens on port `18790` (`VISIONCLAUDE_PORT`). Everything except `/health`, `/` and `/files/<random-name>` needs the pairing token, sent as `Authorization: Bearer <token>`, an `X-VisionClaude-Token` header, or `?token=` in the URL. This protocol is a superset of the original VisionClaude one, so the original iPhone app also works.

## Pairing link (QR code)

```
visionclaude://pair?h=<host>&p=<port>&t=<token>&n=<computer-name>
```

## WebSocket `GET /ws`

JSON text messages in both directions.

### Phone → server

| type | fields | meaning |
|---|---|---|
| `hello` | `app`, `version`, `device`, `platform`, `features[]` | Sent first. Features used: `split_audio`, `permission_relay`, `capture`, `notice`, `ack`. |
| `message` (default when `type` is missing) | `id`, `text`, `source` (`android`/`rayban`/`iphone`), `image` (base64 JPEG/PNG), `mode`, `mode_name`, `mode_prompt` | Something the user said, with an optional photo. |
| `permission` | `request_id`, `behavior` (`allow`/`deny`) | Answer to a permission prompt. A message whose text is `yes abcde` / `no abcde` works too. |
| `capture_response` | `request_id`, `image` or `error`, `source` | Answer to `capture_request`. |
| `ping` | | Answered with `pong`. |

### Server → phone

| type | fields | meaning |
|---|---|---|
| `status` | `status: "connected"`, `mode` (`channel`/`gateway`/`echo`), `claude_connected`, `features[]`, `tts` | Sent on connect. |
| `ack` | `id`, `delivered`, `error?` | The message reached Claude (or why not). |
| `thinking` | `text`, `id?` | Progress note, such as "Using calendar…". |
| `reply` | `id`, `text`, `reply_to?`, `speak`, `audio` (`pending`/`none`), `files[]?`, `edit?` | Claude's answer. With `split_audio`, text arrives at once and audio follows. Older clients get `audio_url` in the reply instead. |
| `audio` | `id`, `url` or `error` | ElevenLabs MP3 for reply `id` (path under `/files/`). |
| `notice` | `id`, `text`, `speak`, `from` | Message typed on the dashboard. |
| `permission_request` | `request_id`, `tool_name`, `description`, `input_preview` | Claude Code wants approval for a tool call. |
| `permission_resolved` | `request_id`, `behavior`, `by` | Someone answered (phone, dashboard). |
| `capture_request` | `request_id` | Claude called `capture_frame`; send a fresh photo. |
| `claude_status` | `connected` | Claude Code connected or disconnected. |
| `error` | `message` | Something went wrong with the last message. |

## HTTP

| Method & path | Auth | Purpose |
|---|---|---|
| `GET /health` | none | `{status, name, mode, version, clients, tts, claude_connected}` |
| `POST /upload` | token | multipart: `id`, `text`, `source`, `image` (original iPhone app). Returns 204. With `request_id` it answers a capture request. |
| `POST /message` | token | JSON `{text, source, id}` |
| `POST /chat` | token | gateway mode only: `{text, images[], conversation_id}` → `{text, tool_calls, conversation_id}` |
| `GET /files/<name>` | none (random names) | TTS audio and files Claude attached |
| `GET /activity` | token or local | recent activity |
| `GET /`, `/api/*`, `/token`, `/local-ip` | this computer only | dashboard |

## Claude Code side

The channel is an MCP server over stdio declaring `experimental: { "claude/channel": {}, "claude/channel/permission": {} }`. Phone messages arrive in the session as:

```
<channel source="visionclaude" chat_id="android" message_id="a…" device="android" user="phone" ts="…" image_path="…/inbox/….jpg" mode="Mechanic">
[Mode: Mechanic. …instructions, only when the mode changes…]
What part is this?
</channel>
```

Tools: `reply(text, reply_to?, files?, speak?)`, `edit_message(message_id, text)`, `capture_frame(reason?)` (returns the image). Permission prompts arrive as `notifications/claude/channel/permission_request` and are answered with `notifications/claude/channel/permission`.
