# First run, one layer at a time

Clairvoyant has three links that can each fail: **Claude Code ↔ server** (on your computer), **phone ↔ server** (your Wi-Fi) and **glasses ↔ phone** (Bluetooth, Meta AI). Test them in this order. When a step fails, you know which link broke, and the fix is in [TROUBLESHOOTING.md](TROUBLESHOOTING.md).

Windows commands are shown; on Linux use the `.sh` scripts instead of `.cmd`.

## 1. Computer only: is Claude Code listening?

1. Run `scripts\setup.cmd` once, then `scripts\start.cmd`. Accept the three Claude Code prompts (trust the folder, use the `clairvoyant` server, "I am using this for local development").
2. In a **second** terminal:
   ```powershell
   scripts\phone-sim.cmd --check
   ```
   You want `Connected to … (Claude Code connected)`.
   - `Nothing answered at http://127.0.0.1:18790` → the server is not running. Is `start.cmd` still open?
   - `Claude Code NOT connected` → Claude Code was started without the channel flag, or in another folder. Close it and use `start.cmd`.
3. Talk to Claude from the terminal, with a photo of anything:
   ```powershell
   scripts\phone-sim.cmd --photo C:\Users\you\Pictures\something.jpg
   ```
   Type `What am I looking at?`. A reply that describes the photo means the whole computer side works, approvals included (they show as `Allow? (y/n)`).

## 2. Phone ↔ computer: is the Wi-Fi path open?

1. Keep `start.cmd` running. On the phone's browser open `http://<computer-ip>:18790/health` (the IP is on the dashboard at <http://localhost:18790>). You want `{"status":"ok"…}`.
   - Times out → firewall, a network marked *Public*, or the phone on a guest network. Run `cd server && npm run doctor`.
2. Install `Clairvoyant-standard.apk` from the [latest release](https://github.com/bluebricks7/clairvoyant-code/releases/latest), open it, allow camera and microphone, scan the dashboard QR code.
3. If Claude does not answer, stop Claude Code and run `scripts\echo-test.cmd` instead. The app should hear back "I heard: …". If echo works and step 1 worked, the app and the channel disagree about something; that is a bug to report.

## 3. The real thing

1. With `start.cmd` running, say **"What am I looking at?"**.
2. Try one approval (in the default `ask` mode): say **"Create a file called hello.txt in this folder"**. The phone reads the request aloud; say "yes".
3. Turn on **Hands-free**, lock the phone, and say **"Hey Claude"**. After the beep, ask your question. The "Clairvoyant is listening" notification must stay. If it stops after a minute or two, set the app's battery use to **Unrestricted**.

## 4. Glasses (glasses build, Android 12+)

1. Install `Clairvoyant-glasses.apk` over the standard one (same signing key, so it updates in place).
2. Follow [GLASSES.md](GLASSES.md): Developer Mode in Meta AI, then **Settings → Connect glasses via Meta AI**, then switch the camera to *Glasses*.
3. Check in this order: live view appears → "What am I looking at?" uses the glasses photo → with the phone in your pocket, a reply plays in the glasses.

## What to send back when something fails

- Which step and what you saw (a screenshot of the app is ideal).
- The last 50 lines of `%USERPROFILE%\.claude\channels\clairvoyant\server.log` (Linux: `~/.claude/channels/clairvoyant/server.log`).
- Phone model and Android version; for glasses, the Meta AI app version.
- If the app closed by itself, the time it happened, so it can be matched with the log.
