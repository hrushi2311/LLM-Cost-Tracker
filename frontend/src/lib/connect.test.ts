import { describe, expect, it } from 'vitest'
import { envSnippet, longMask, proxyBaseUrl, shortMask, slug } from './connect'
import { GREY, PALETTE, agentColors } from './colors'

describe('slug', () => {
  it('matches the tracker rules', () => {
    expect(slug('Customer Support Bot')).toBe('customer-support-bot')
    expect(slug('  --Billing__Agent!!  ')).toBe('billing-agent')
    expect(slug('a'.repeat(70))).toHaveLength(64)
    expect(slug('ok-' + 'b'.repeat(60) + '-cut')).not.toMatch(/-$/)
    expect(slug('***')).toBe('')
  })
})

describe('URL builder', () => {
  const origin = 'http://localhost:8080'

  it('builds base URLs with and without an agent', () => {
    expect(proxyBaseUrl(origin, 'openai')).toBe('http://localhost:8080/proxy/openai')
    expect(proxyBaseUrl(origin + '/', 'anthropic', 'Billing Agent')).toBe(
      'http://localhost:8080/proxy/anthropic/agent/billing-agent',
    )
    expect(proxyBaseUrl(origin, 'openai', '   ')).toBe('http://localhost:8080/proxy/openai')
  })

  it('updates the .env snippet as you type', () => {
    expect(envSnippet(origin, 'openai', 'billing-agent', 'trk_••••3f9a')).toBe(
      [
        '# .env for this agent',
        'OPENAI_BASE_URL=http://localhost:8080/proxy/openai/agent/billing-agent',
        '# default header on every request',
        'X-Tracker-Key=trk_••••3f9a',
      ].join('\n'),
    )
    expect(envSnippet(origin, 'anthropic', '', 'k')).toContain('ANTHROPIC_BASE_URL=http://localhost:8080/proxy/anthropic\n')
  })

  it('masks keys for display', () => {
    expect(shortMask('trk_…3f9a')).toBe('trk_••••3f9a')
    expect(longMask('trk_…3f9a')).toBe('trk_' + '•'.repeat(16) + '3f9a')
  })
})

describe('agent colours', () => {
  const agent = (id: string, name: string, firstSeen: string, source = 'path', displayName: string | null = null) => ({
    id, name, displayName, source, firstSeen,
  })

  it('are stable: by first seen, then name; unnamed fingerprints are grey', () => {
    const agents = [
      agent('t', 'triage-agent', '2026-11-01T00:00:00Z'),
      agent('s', 'summary-agent', '2026-10-21T00:00:00Z'),
      agent('f', 'agent-a3f9', '2026-11-07T00:00:00Z', 'fingerprint'),
      agent('r', 'refund-agent', '2026-11-01T00:00:00Z', 'header'),
    ]
    const colors = agentColors(agents)
    expect(colors.get('s')).toBe(PALETTE[0])
    expect(colors.get('r')).toBe(PALETTE[1])
    expect(colors.get('t')).toBe(PALETTE[2])
    expect(colors.get('f')).toBe(GREY)
    // Order of the input list does not matter.
    expect(agentColors([...agents].reverse())).toEqual(colors)
  })

  it('a named fingerprint agent gets a real colour', () => {
    const colors = agentColors([agent('f', 'agent-a3f9', '2026-11-07T00:00:00Z', 'fingerprint', 'Email drafter')])
    expect(colors.get('f')).toBe(PALETTE[0])
  })
})
