// Optional ElevenLabs voice for replies. The key stays on this computer; the phone
// just downloads the finished MP3 from /files/<random-name>.mp3.

import { randomBytes } from 'node:crypto'
import { mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { OUTBOX_DIR } from '../config.mjs'

export const DEFAULT_VOICE_ID = 'XB0fDUnXU5powFXDhCwa' // "Charlotte", the original VisionClaude default
export const DEFAULT_TTS_MODEL = 'eleven_flash_v2_5'

/** Turns chat-style markdown into something that sounds right when read aloud. */
export function speakableText(text) {
  return String(text ?? '')
    .replace(/```[\s\S]*?```/g, ' (code omitted) ')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\((?:https?:\/\/)?[^)]*\)/g, '$1')
    .replace(/https?:\/\/\S+/g, 'a link')
    .replace(/^#{1,6}\s+/gm, '')
    .replace(/^\s*[-*+]\s+/gm, '')
    .replace(/^\s*\d+\.\s+/gm, '')
    .replace(/(\*\*|__)(.*?)\1/g, '$2')
    .replace(/(\*|_)(.*?)\1/g, '$2')
    .replace(/[|>]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
}

export class ElevenLabsTts {
  constructor() {
    this.reload()
  }

  reload() {
    this.apiKey = process.env.ELEVENLABS_API_KEY || ''
    this.voiceId = process.env.ELEVENLABS_VOICE_ID || DEFAULT_VOICE_ID
    this.modelId = process.env.ELEVENLABS_MODEL_ID || DEFAULT_TTS_MODEL
  }

  get enabled() {
    return Boolean(this.apiKey)
  }

  /**
   * Synthesizes speech and stores it in the outbox.
   * @returns {Promise<{ url: string } | { error: string }>}
   */
  async synthesize(text) {
    if (!this.apiKey) return { error: 'ElevenLabs is not configured' }
    const spoken = speakableText(text).slice(0, 2500)
    if (!spoken) return { error: 'nothing to say' }
    try {
      const res = await fetch(
        `https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(this.voiceId)}?output_format=mp3_44100_128`,
        {
          method: 'POST',
          headers: { 'content-type': 'application/json', accept: 'audio/mpeg', 'xi-api-key': this.apiKey },
          body: JSON.stringify({
            text: spoken,
            model_id: this.modelId,
            voice_settings: { stability: 0.5, similarity_boost: 0.75 },
          }),
          signal: AbortSignal.timeout(20000),
        },
      )
      if (!res.ok) {
        const detail = (await res.text().catch(() => '')).slice(0, 200)
        return { error: `ElevenLabs HTTP ${res.status} ${detail}` }
      }
      const audio = Buffer.from(await res.arrayBuffer())
      mkdirSync(OUTBOX_DIR, { recursive: true })
      // Unguessable name: the file URL is the only "key" a phone needs to fetch it.
      const name = `tts-${Date.now()}-${randomBytes(12).toString('hex')}.mp3`
      writeFileSync(join(OUTBOX_DIR, name), audio)
      return { url: `/files/${name}` }
    } catch (err) {
      return { error: `ElevenLabs request failed: ${err?.message ?? err}` }
    }
  }

  /** Lists the voices this key can use (v2 API, falling back to the legacy v1 list). */
  async listVoices() {
    if (!this.apiKey) return []
    const headers = { 'xi-api-key': this.apiKey }
    for (const url of ['https://api.elevenlabs.io/v2/voices?page_size=100', 'https://api.elevenlabs.io/v1/voices']) {
      try {
        const res = await fetch(url, { headers, signal: AbortSignal.timeout(10000) })
        if (!res.ok) continue
        const body = await res.json()
        return (body.voices ?? []).map(v => ({
          voice_id: v.voice_id,
          name: v.name,
          category: v.category ?? '',
          description: v.labels ? Object.values(v.labels).filter(Boolean).join(', ') : '',
        }))
      } catch {
        /* try the next endpoint */
      }
    }
    return []
  }
}
