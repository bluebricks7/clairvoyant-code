#!/usr/bin/env bash
# Plays the phone from this computer, so you can check that Claude Code answers
# before you use the real phone. Start the server first (start.sh or echo-test.sh).
#   ./scripts/phone-sim.sh                     chat from this terminal
#   ./scripts/phone-sim.sh --check             is the server up and Claude Code attached?
#   ./scripts/phone-sim.sh --photo ~/desk.jpg  every message carries that photo
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec node "$ROOT/server/src/phone-sim.mjs" "$@"
