# Roadmap

Where Clairvoyant stands (December 2026): the server, both Android builds and release v1.0.0 exist, build in CI and pass their tests. The first runs on a real phone and real glasses are done.

## Done: prove it on real hardware

1. **First run on an Android phone** (Samsung SM-S938U, 2026-12-15). Pairing, photos, the approval prompt and the locked phone all worked.
2. **First run with Ray-Ban glasses** (2026-12-26). The camera, the mic and replies worked. The issues it found are listed under step 3.

## Next: make it solid

3. **Fix what the first runs found**, then publish v1.0.1. Fixed on the `clairvoyant/glasses-field-fixes` branch, still to be checked on the phone and glasses:
   - Hands-free stopped for good on any recognizer error ("busy", "interrupted"), and showed only a banner. It now retries with back-off, and says out loud when it stops.
   - With the glasses mic, the Bluetooth route was switched off and on every few seconds during silence: a click in the glasses and 0.7 s of delay each time. It now stays up.
   - Pausing mid-sentence sent half a sentence. Hands-free now waits 1.2 s for you to carry on and joins the pieces. Tap the mic to send straight away.
   - The mic-on blip played in the glasses. The beep is now muted every time hands-free starts by itself, including on the call audio stream used with a Bluetooth mic.
   - Glasses photos were black with the phone locked, because they came from the on-screen preview. They are now decoded from the video stream itself.
   - Still photos came out sideways (EXIF rotation ignored), and they make the glasses play a shutter sound. They are now rotated upright and used only when *Take still photos* is on or there is no video.
   - Not yet looked at: some replies reached only one of the two connected devices.
4. **Real version numbers.** `versionCode` is fixed at 1 and the server's `VERSION` is hard-coded. Derive both from the release tag in CI (for example `v1.2.3` → versionName `1.2.3`, versionCode `10203`), so Android always treats a new release as an update and bug reports name the right version.
5. **Use away from home Wi-Fi.** Test with Tailscale on the phone and the computer, check the dashboard QR offers the Tailscale address, and write the steps into TROUBLESHOOTING.md.
6. **Phone simulator in the Windows CI job.** The server tests already run on Windows; add one `phone-sim --say` run against the echo server as a smoke test of the scripts.

## Later: worth deciding on

7. **Encrypted link on the LAN.** Today it is plain HTTP/WebSocket with a token. A self-signed certificate whose fingerprint travels in the pairing QR would encrypt it without a certificate authority.
8. **Phone-only mode.** Call the Claude API straight from the phone, with no computer. Simpler for some people, but the phone then holds an API key and loses your computer's MCP tools and files. This changes the project's design.
9. **Hands-free start from the glasses.** Done with an offline "Hey Claude" wake phrase on the phone (Vosk). A tap on the glasses could still be added if Meta's toolkit exposes one.
10. **Wider release.** Registering the app in Meta's Wearables Developer Center (app ID and client token in `local.properties`) lets glasses users install it without Developer Mode. A store listing would also need a privacy policy.
