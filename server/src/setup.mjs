#!/usr/bin/env node
// Registers the VisionClaude channel with Claude Code for a project folder.
// Writes <project>/.mcp.json and <project>/.claude/settings.local.json, merging
// with whatever is already there. Called by scripts/setup.ps1 and scripts/setup.sh.
//
//   node server/src/setup.mjs [--project <folder>] [--port <n>]

import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { SERVER_DIR } from './config.mjs'

const argv = process.argv.slice(2)
const option = (name, fallback) => {
  const i = argv.indexOf(name)
  return i >= 0 && argv[i + 1] ? argv[i + 1] : fallback
}

const project = resolve(option('--project', join(SERVER_DIR, '..')))
const port = option('--port', null)
const channelScript = join(SERVER_DIR, 'src', 'channel.mjs').replace(/\\/g, '/')

function readJson(file) {
  if (!existsSync(file)) return {}
  const text = readFileSync(file, 'utf8').replace(/^﻿/, '')
  if (!text.trim()) return {}
  try {
    return JSON.parse(text)
  } catch (err) {
    throw new Error(`${file} is not valid JSON (${err.message}). Fix or delete it and run setup again.`)
  }
}

function writeJson(file, value) {
  writeFileSync(file, JSON.stringify(value, null, 2) + '\n', 'utf8') // UTF-8 without BOM
}

mkdirSync(project, { recursive: true })

// 1. .mcp.json: tells Claude Code how to start the channel.
const mcpFile = join(project, '.mcp.json')
const mcp = readJson(mcpFile)
mcp.mcpServers ??= {}
mcp.mcpServers.visionclaude = {
  command: 'node',
  args: [channelScript],
  ...(port ? { env: { VISIONCLAUDE_PORT: String(port) } } : {}),
}
writeJson(mcpFile, mcp)

// 2. .claude/settings.local.json: approve the server and its own tools, so the
//    phone does not need a permission prompt for every reply.
const settingsDir = join(project, '.claude')
mkdirSync(settingsDir, { recursive: true })
const settingsFile = join(settingsDir, 'settings.local.json')
const settings = readJson(settingsFile)
settings.permissions ??= {}
const allow = new Set(settings.permissions.allow ?? [])
for (const rule of [
  'mcp__visionclaude__reply',
  'mcp__visionclaude__edit_message',
  'mcp__visionclaude__capture_frame',
  'Read(~/.claude/channels/visionclaude/**)',
]) {
  allow.add(rule)
}
settings.permissions.allow = [...allow]
const enabled = new Set(settings.enabledMcpjsonServers ?? [])
enabled.add('visionclaude')
settings.enabledMcpjsonServers = [...enabled]
writeJson(settingsFile, settings)

process.stdout.write(
  [
    `  ✓ ${mcpFile}`,
    `  ✓ ${settingsFile}`,
    `    (allows VisionClaude's reply/capture tools and reading phone photos without prompts)`,
    '',
  ].join('\n'),
)
