#!/usr/bin/env bash
# Starts Claude Code with the VisionClaude channel (Linux/macOS).
#   ./scripts/start.sh [ask|auto|bypass] [extra claude arguments...]
#   ask    (default) Claude Code asks before risky actions; prompts also appear on the phone
#   auto   Claude Code auto mode (a safety classifier approves routine actions)
#   bypass skip all permission prompts (only in a trusted folder you are watching)
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE="${1:-ask}"
[ $# -gt 0 ] && shift
[ -f "$ROOT/.mcp.json" ] || { echo "Run ./scripts/setup.sh first."; exit 1; }
command -v claude >/dev/null 2>&1 || { echo "Install Claude Code: curl -fsSL https://claude.ai/install.sh | bash"; exit 1; }
ARGS=(--dangerously-load-development-channels server:visionclaude)
case "$MODE" in
  ask) ;;
  auto) ARGS+=(--permission-mode auto) ;;
  bypass) ARGS+=(--dangerously-skip-permissions) ;;
  *) echo "Unknown mode '$MODE' (use ask, auto or bypass)"; exit 1 ;;
esac
cd "$ROOT"
echo "Starting Claude Code with VisionClaude ($MODE mode). Dashboard: http://localhost:18790"
echo 'Confirm the development channel prompt with "I am using this for local development".'
exec claude "${ARGS[@]}" "$@"
