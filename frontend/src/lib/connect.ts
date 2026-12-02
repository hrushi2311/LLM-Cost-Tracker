// The Connect app page's URL builder. Slug rules match the tracker's (attribution/Slugs.java): lowercase,
// [a-z0-9-], other characters become '-', repeats collapse, dashes trimmed, at most 64 characters.

export type Provider = 'openai' | 'anthropic'

export const ENV_VARS: Record<Provider, string> = {
  openai: 'OPENAI_BASE_URL',
  anthropic: 'ANTHROPIC_BASE_URL',
}

export function slug(name: string): string {
  return name
    .toLowerCase()
    .replace(/[^a-z0-9-]/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64)
    .replace(/-+$/g, '')
}

/** "http://localhost:8080/proxy/openai", or with an agent ".../proxy/openai/agent/billing-agent". */
export function proxyBaseUrl(origin: string, provider: Provider, agentName = ''): string {
  const base = origin.replace(/\/+$/, '') + '/proxy/' + provider
  const s = slug(agentName)
  return s ? `${base}/agent/${s}` : base
}

/** The .env snippet shown under the builder. */
export function envSnippet(origin: string, provider: Provider, agentName: string, keyShown: string): string {
  const s = slug(agentName)
  return [
    s ? '# .env for this agent' : '# .env',
    `${ENV_VARS[provider]}=${proxyBaseUrl(origin, provider, agentName)}`,
    '# default header on every request',
    `X-Tracker-Key=${keyShown}`,
  ].join('\n')
}

/** "trk_••••3f9a" from the API's masked form "trk_…3f9a". */
export function shortMask(keyMasked: string): string {
  return keyMasked.replace('…', '••••')
}

/** A longer mask for the key field: "trk_••••••••••••••••3f9a". */
export function longMask(keyMasked: string): string {
  return keyMasked.replace('…', '•'.repeat(16))
}
