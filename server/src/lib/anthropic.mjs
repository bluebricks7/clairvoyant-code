// Minimal Claude Messages API client using the built-in fetch (no SDK needed).

const RETRYABLE = new Set([408, 429, 500, 502, 503, 504, 529])

export class AnthropicError extends Error {
  constructor(status, message, type) {
    super(message)
    this.status = status
    this.type = type
  }
}

/**
 * @param {{ apiKey: string, baseUrl?: string, model: string, system?: any, messages: any[], tools?: any[], maxTokens?: number, timeoutMs?: number }} req
 */
export async function createMessage(req) {
  const baseUrl = (req.baseUrl || process.env.ANTHROPIC_BASE_URL || 'https://api.anthropic.com').replace(/\/+$/, '')
  const body = {
    model: req.model,
    max_tokens: req.maxTokens ?? 1024,
    messages: req.messages,
    ...(req.system ? { system: req.system } : {}),
    ...(req.tools?.length ? { tools: req.tools } : {}),
  }
  let lastError
  for (let attempt = 0; attempt < 3; attempt++) {
    let res
    try {
      res = await fetch(`${baseUrl}/v1/messages`, {
        method: 'POST',
        headers: {
          'content-type': 'application/json',
          'x-api-key': req.apiKey,
          'anthropic-version': '2023-06-01',
        },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(req.timeoutMs ?? 120000),
      })
    } catch (err) {
      lastError = new AnthropicError(0, `Could not reach the Claude API: ${err?.message ?? err}`, 'network_error')
      await new Promise(r => setTimeout(r, 800 * (attempt + 1)))
      continue
    }
    if (res.ok) return res.json()
    let message = res.statusText
    let type = 'api_error'
    try {
      const err = await res.json()
      message = err?.error?.message ?? message
      type = err?.error?.type ?? type
    } catch {
      /* not JSON */
    }
    lastError = new AnthropicError(res.status, message, type)
    if (!RETRYABLE.has(res.status)) break
    const retryAfter = Number(res.headers.get('retry-after'))
    await new Promise(r => setTimeout(r, Number.isFinite(retryAfter) && retryAfter > 0 ? Math.min(retryAfter, 10) * 1000 : 1000 * (attempt + 1)))
  }
  throw lastError
}
