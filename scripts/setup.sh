#!/usr/bin/env bash
# One-time setup of VisionClaude on Linux or macOS.
#   ./scripts/setup.sh [port]
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PORT="${1:-18790}"
ok()   { printf '  \033[32m[ok]\033[0m %s\n' "$1"; }
warn() { printf '  \033[33m[!]\033[0m  %s\n' "$1"; }

printf '\n  \033[33mVisionClaude setup for %s\033[0m\n\n' "$(uname -s)"

if ! command -v node >/dev/null 2>&1; then
  warn "Node.js not found. Install Node 20+ (https://nodejs.org, or your package manager / nvm), then rerun."
  exit 1
fi
NODE_MAJOR="$(node -p 'process.versions.node.split(".")[0]')"
if [ "$NODE_MAJOR" -lt 20 ]; then
  warn "Node.js $(node -v) is too old; install Node 20 or newer."
  exit 1
fi
ok "Node.js $(node -v)"

if command -v claude >/dev/null 2>&1; then
  ok "Claude Code $(claude --version 2>/dev/null | head -n1)"
else
  warn "Claude Code not found. Install: curl -fsSL https://claude.ai/install.sh | bash"
fi

if [ "$PORT" != "18790" ]; then
  node "$ROOT/server/src/setup.mjs" --project "$ROOT" --port "$PORT"
else
  node "$ROOT/server/src/setup.mjs" --project "$ROOT"
fi

if command -v ufw >/dev/null 2>&1 && sudo -n true 2>/dev/null && sudo ufw status 2>/dev/null | grep -q "Status: active"; then
  if ! sudo ufw status | grep -q "^$PORT/tcp"; then
    read -r -p "  ufw is active. Allow TCP $PORT for your phone? [Y/n] " answer
    if [ -z "$answer" ] || [[ "$answer" =~ ^[Yy] ]]; then sudo ufw allow "$PORT/tcp" && ok "ufw: allowed $PORT/tcp"; fi
  fi
fi

echo
VISIONCLAUDE_PORT="$PORT" node "$ROOT/server/src/doctor.mjs"
cat <<NEXT

  Next:
    1. Install the Android app (see README).
    2. Start Claude Code with the channel:   ./scripts/start.sh
    3. Scan the QR code on http://localhost:$PORT with the app.

NEXT
