#!/usr/bin/env bash
# Tests the phone connection without Claude: every message is echoed back.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec node "$ROOT/server/src/echo.mjs" "$@"
