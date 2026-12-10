<#
.SYNOPSIS
  One-time setup of VisionClaude on Windows (PowerShell 5.1 or 7).

.DESCRIPTION
  Checks Node.js and Claude Code, registers the VisionClaude channel for this folder
  (.mcp.json + .claude\settings.local.json), optionally opens the Windows Firewall
  port for your phone, and runs the network check.

.EXAMPLE
  .\scripts\setup.ps1
  .\scripts\setup.ps1 -Firewall          # also add the firewall rule (asks for admin)
  .\scripts\setup.ps1 -Port 18800
#>
param(
  [switch]$Firewall,
  [int]$Port = 18790
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot

function Ok([string]$m) { Write-Host "  [ok] $m" -ForegroundColor Green }
function Warn([string]$m) { Write-Host "  [!]  $m" -ForegroundColor Yellow }

Write-Host ''
Write-Host '  VisionClaude setup for Windows' -ForegroundColor DarkYellow
Write-Host ''

# 1. Node.js 20+
$node = Get-Command node -ErrorAction SilentlyContinue
if (-not $node) {
  Warn 'Node.js was not found. Install the LTS version, then open a NEW terminal and run this again:'
  Write-Host '       winget install OpenJS.NodeJS.LTS'
  exit 1
}
$nodeVersion = (& node -p "process.versions.node").Trim()
if ([int]($nodeVersion.Split('.')[0]) -lt 20) {
  Warn "Node.js $nodeVersion is too old. Install Node 20 or newer (winget upgrade OpenJS.NodeJS.LTS)."
  exit 1
}
Ok "Node.js $nodeVersion"

# 2. Claude Code
$claude = Get-Command claude -ErrorAction SilentlyContinue
if ($claude) {
  $claudeVersion = (& claude --version 2>$null | Select-Object -First 1)
  Ok "Claude Code $claudeVersion"
} else {
  Warn 'Claude Code was not found. Install it (PowerShell), then open a new terminal:'
  Write-Host '       irm https://claude.ai/install.ps1 | iex'
}

# 3. Register the channel for this folder.
$setupArgs = @((Join-Path $Root 'server\src\setup.mjs'), '--project', $Root)
if ($Port -ne 18790) { $setupArgs += @('--port', "$Port") }
& node @setupArgs
if ($LASTEXITCODE -ne 0) { Warn 'Could not write the Claude Code settings.'; exit 1 }

# 4. Network profile: Windows blocks incoming connections on "Public" networks.
try {
  $public = Get-NetConnectionProfile -ErrorAction Stop | Where-Object { $_.NetworkCategory -eq 'Public' }
  foreach ($p in $public) {
    Warn "Network '$($p.Name)' ($($p.InterfaceAlias)) is set to Public, so your phone may be blocked."
    Write-Host "       Fix (admin PowerShell): Set-NetConnectionProfile -InterfaceAlias '$($p.InterfaceAlias)' -NetworkCategory Private"
  }
} catch { }

# 5. Firewall rule for the phone port.
$ruleName = "VisionClaude ($Port)"
$existing = $null
try { $existing = Get-NetFirewallRule -DisplayName $ruleName -ErrorAction SilentlyContinue } catch { }
if ($existing) {
  Ok "Firewall rule '$ruleName' already exists"
} else {
  $add = $Firewall
  if (-not $add) {
    $answer = Read-Host "  Allow your phone through Windows Firewall on TCP port $Port now? (needs admin) [Y/n]"
    $add = ($answer -eq '' -or $answer -match '^[Yy]')
  }
  if ($add) {
    $cmd = "New-NetFirewallRule -DisplayName '$ruleName' -Direction Inbound -Protocol TCP -LocalPort $Port -Action Allow -Profile Private | Out-Null"
    $isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    try {
      if ($isAdmin) {
        Invoke-Expression $cmd
      } else {
        $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($cmd))
        Start-Process powershell -Verb RunAs -Wait -ArgumentList "-NoProfile -EncodedCommand $encoded"
      }
      Ok "Firewall rule '$ruleName' added (Private networks)"
    } catch {
      Warn "Could not add the firewall rule. Run this in an admin PowerShell:"
      Write-Host "       $cmd"
    }
  } else {
    Warn 'Skipped. If the phone cannot connect, allow node.exe when Windows asks, or run setup.ps1 -Firewall.'
  }
}

# 6. Network check.
Write-Host ''
$env:VISIONCLAUDE_PORT = "$Port"
& node (Join-Path $Root 'server\src\doctor.mjs')

Write-Host ''
Write-Host '  Next:' -ForegroundColor DarkYellow
Write-Host '    1. Install the Android app (see README).'
Write-Host '    2. Start Claude Code with the channel:   .\scripts\start.ps1'
Write-Host "    3. Scan the QR code on http://localhost:$Port with the app."
Write-Host ''
