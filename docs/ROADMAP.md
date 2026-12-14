# Roadmap

Where Clairvoyant stands (December 2026): the server, both Android builds and release v1.0.0 exist, build in CI and pass their tests. **Nothing has run on a real phone or real glasses yet.** That is the only thing blocking everything below.

## Now: prove it on real hardware

1. **First run on an Android phone.** Follow [FIRST-RUN.md](FIRST-RUN.md) steps 1 to 3 on Windows. Needs a person with a phone; it cannot be done in CI.
2. **First run with Ray-Ban glasses.** FIRST-RUN.md step 4. Needs the glasses, an Android 12+ phone and Developer Mode in Meta AI. The HEVC live view and Bluetooth mic routing are the parts most likely to differ between phones.

## Next: make it solid

3. **Fix what the first runs find**, then publish v1.0.1.
4. **Real version numbers.** `versionCode` is fixed at 1 and the server's `VERSION` is hard-coded. Derive both from the release tag in CI (for example `v1.2.3` → versionName `1.2.3`, versionCode `10203`), so Android always treats a new release as an update and bug reports name the right version.
5. **Use away from home Wi-Fi.** Test with Tailscale on the phone and the computer, check the dashboard QR offers the Tailscale address, and write the steps into TROUBLESHOOTING.md.
6. **Phone simulator in the Windows CI job.** The server tests already run on Windows; add one `phone-sim --say` run against the echo server as a smoke test of the scripts.

## Later: worth deciding on

7. **Encrypted link on the LAN.** Today it is plain HTTP/WebSocket with a token. A self-signed certificate whose fingerprint travels in the pairing QR would encrypt it without a certificate authority.
8. **Phone-only mode.** Call the Claude API straight from the phone, with no computer. Simpler for some people, but the phone then holds an API key and loses your computer's MCP tools and files. This changes the project's design.
9. **Hands-free start from the glasses.** A wake word, or a tap on the glasses, to start listening. Depends on what Meta's toolkit exposes; check the toolkit's changelog first.
10. **Wider release.** Registering the app in Meta's Wearables Developer Center (app ID and client token in `local.properties`) lets glasses users install it without Developer Mode. A store listing would also need a privacy policy.
