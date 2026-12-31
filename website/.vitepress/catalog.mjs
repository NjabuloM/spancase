// Only these sources are published. Each entry gives its sidebar label, site route and repository path.
export const stable = '0.1.0'
export const tag = `v${stable}`
export const repo = 'https://github.com/NjabuloM/spancase'
export const release = `${repo}/releases/tag/${tag}`

const groups = {
  'Start here': [
    ['Getting started', 'guide/getting-started', 'website/src/guide/getting-started.md']
  ],
  Concepts: [
    ['Events and recordings', 'concepts/events', 'docs/ADR/ADR-001-execution-event-model.md'],
    ['Recording storage', 'concepts/storage', 'docs/recording-storage.md'],
    ['Request matching', 'concepts/matching', 'docs/request-matching.md']
  ],
  Guides: [
    ['Replay offline', 'guide/replay', 'docs/deterministic-replay.md'],
    ['Select models and tools', 'guide/strategies', 'docs/interaction-strategies.md'],
    ['Write contracts', 'guide/contracts', 'docs/behavioral-contracts.md'],
    ['Verify live behaviour', 'guide/verify', 'docs/live-verification.md'],
    ['Compare runs', 'guide/diff', 'docs/behavioral-diff.md']
  ],
  Integrations: [
    ['LangChain4j capture', 'integrations/langchain4j', 'docs/langchain4j-capture.md'],
    ['JUnit 5 scenarios', 'integrations/junit', 'docs/junit-scenarios.md'],
    ['OpenTelemetry', 'integrations/opentelemetry', 'docs/ADR/ADR-006-opentelemetry-positioning.md']
  ],
  Examples: [
    ['Customer lookup', 'examples/customer-lookup', 'examples/customer-lookup/README.md']
  ],
  Security: [
    ['Safe use', 'security/safe-use', 'docs/security.md'],
    ['Privacy and redaction', 'security/privacy', 'docs/ADR/ADR-007-privacy-and-redaction.md']
  ],
  Architecture: [
    ['How SpanCase works', 'architecture/overview', 'docs/architecture.md'],
    ['Replay identity', 'architecture/identity', 'docs/ADR/ADR-002-request-identity-and-replay-matching.md'],
    ['Baseline approval', 'architecture/approval', 'docs/ADR/ADR-004-recording-and-baseline-lifecycle.md']
  ],
  Releases: [
    [`${stable} compatibility`, `releases/${stable}`, `docs/releases/${stable}.md`]
  ]
}

export const pages = new Map([
  ['index.md', 'website/src/index.md'],
  ...Object.values(groups).flat().map(([, route, source]) => [`${route}.md`, source])
])

export const sidebar = Object.entries(groups).map(([text, entries]) => ({
  text,
  items: entries.map(([label, route]) => ({ text: label, link: `/${route}` }))
}))

export const sourceUrl = file => `${repo}/blob/main/${file}`
