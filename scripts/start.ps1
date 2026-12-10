<#
.SYNOPSIS
  Starts Claude Code with the VisionClaude channel (Windows).

.PARAMETER Mode
  ask    (default) Claude Code asks before risky actions; prompts also appear on the phone.
  auto   Claude Code auto mode: a safety classifier approves routine actions.
  bypass Skip all permission prompts. Only for a trusted folder you are watching.

.EXAMPLE
  .\scripts\start.ps1
  .\scripts\start.ps1 -Mode auto
#>
param(
  [ValidateSet('ask', 'auto', 'bypass')]
  [string]$Mode = 'ask',
  [Parameter(ValueFromRemainingArguments = $true)]
  [string[]]$Extra
)

$Root = Split-Path -Parent $PSScriptRoot
if (-not (Test-Path (Join-Path $Root '.mcp.json'))) {
  Write-Host 'Run .\scripts\setup.ps1 first.' -ForegroundColor Yellow
  exit 1
}
if (-not (Get-Command claude -ErrorAction SilentlyContinue)) {
  Write-Host 'Claude Code is not installed: irm https://claude.ai/install.ps1 | iex' -ForegroundColor Yellow
  exit 1
}

Set-Location $Root
$cliArgs = @('--dangerously-load-development-channels', 'server:visionclaude')
switch ($Mode) {
  'auto' { $cliArgs += @('--permission-mode', 'auto') }
  'bypass' { $cliArgs += '--dangerously-skip-permissions' }
}
if ($Extra) { $cliArgs += $Extra }

Write-Host "Starting Claude Code with VisionClaude ($Mode mode). Dashboard: http://localhost:18790" -ForegroundColor DarkYellow
Write-Host 'Claude Code will ask you to confirm the development channel: choose "I am using this for local development".'
& claude @cliArgs
