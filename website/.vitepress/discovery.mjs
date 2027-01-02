import { pages, stable } from './catalog.mjs'

// One public address drives routing, canonical links, social cards and the sitemap.
export const site = new URL(process.env.DOCS_URL ?? 'https://njabulom.github.io/spancase/')
if (site.protocol !== 'https:' || site.username || site.password || site.search || site.hash) {
  throw new Error('DOCS_URL must be a public HTTPS site URL without credentials, query or fragment.')
}
const base = process.env.DOCS_BASE ?? site.pathname
if (!['/spancase/', '/'].includes(base)) throw new Error('DOCS_BASE must be /spancase/ or /')
site.pathname = base
export const production = process.env.DOCS_PRODUCTION === 'true'
export const revision = process.env.DOCS_REVISION
if (revision !== undefined && !/^[0-9a-f]{40}$/.test(revision)) throw new Error('Expected a full DOCS_REVISION')
const noindex = ['meta', { name: 'robots', content: 'noindex' }]

// Keep site copy out of the repository guides. Site-owned pages can use front matter.
const descriptions = {
  'concepts/events': 'Follow an agent execution from ordered model and tool events to the manifest and payloads stored in a SpanCase recording.',
  'concepts/storage': 'Configure capture, save a recording, inspect its files and select an approved baseline for replay.',
  'concepts/matching': 'Diagnose model drift and tool mismatches by comparing request identities, arguments and normalisation rules.',
  'guide/replay': 'Replay a LangChain4j agent offline with recorded model responses and tool results, then check that every interaction was consumed.',
  'guide/strategies': 'Choose recorded or live model responses and decide whether to replay, stub, run or deny tool calls.',
  'guide/contracts': 'Write rules for call counts, order, arguments and execution time. Interpret violations and missing evidence.',
  'guide/verify': 'Check a fresh agent run against behavioural contracts using controlled tools and explicit live model settings.',
  'guide/diff': 'Compare an agent run with its approved baseline and distinguish observed changes from contract failures.',
  'integrations/langchain4j': 'Capture model turns and tool calls from a LangChain4j application with stable operation identities.',
  'integrations/junit': 'Run SpanCase scenarios in JUnit 5 and see how violations, missing evidence and skipped rules affect the test.',
  'integrations/opentelemetry': 'Learn how OpenTelemetry traces complement the evidence SpanCase uses for replay and behavioural tests.',
  'examples/customer-lookup': 'Run the local customer lookup example to see a duplicate call, a prompt change and a rejected baseline candidate.',
  'security/safe-use': 'Isolate external effects, protect credentials and review recordings before sharing a SpanCase test.',
  'security/privacy': 'Understand how capture policies and redaction affect replay, contract evaluation and baseline approval.',
  'architecture/overview': 'Trace a recording through the SpanCase core, LangChain4j adapter and JUnit integration.',
  'architecture/identity': 'See how logical addresses, request fingerprints and drift policies determine which interactions can replay.',
  'architecture/approval': 'Follow a candidate recording through contract checks and explicit promotion to an approved baseline.',
  [`releases/${stable}`]: `Install SpanCase ${stable} from source and check supported Java, LangChain4j and recording versions.`
}

function pageUrl(route) {
  return new URL(route === 'index.md' ? '' : route.replace(/\.md$/, '.html'), site).href
}

export const discovery = {
  base: site.pathname,
  head: [
    ['link', { rel: 'icon', type: 'image/svg+xml', href: `${site.pathname}mark.svg` }],
    ...(production && revision ? [['meta', { name: 'spancase-revision', content: revision }]] : []),
    ...(production ? [] : [noindex])
  ],
  transformPageData(page) {
    const { relativePath, frontmatter } = page
    if (!pages.has(relativePath)) throw new Error(`Unlisted documentation page: ${relativePath}`)
    const description = page.description || descriptions[relativePath.slice(0, -3)]
    if (!description || !page.title) throw new Error(`Missing title or description for ${relativePath}`)
    const url = pageUrl(relativePath)
    const social = {
      type: 'website',
      title: `${page.title} | SpanCase`,
      description,
      url,
      image: new URL('social.png', site).href,
      'image:alt': 'SpanCase agent testing for Java. The answer passes while a duplicate tool call fails the count rule.'
    }
    // Page-level tags also update when a reader navigates without reloading.
    frontmatter.head = [
      ...(frontmatter.head ?? []),
      ['link', { rel: 'canonical', href: url }],
      ...Object.entries(social).map(([key, content]) => ['meta', { property: 'og:' + key, content }]),
      ['meta', { name: 'twitter:card', content: 'summary_large_image' }]
    ]
    return { description }
  },
  transformHead({ page }) {
    if (production && page === '404.md') return [noindex]
  },
  sitemap: production ? {
    hostname: site.href,
    transformItems: () => Array.from(pages.keys(), route => ({ url: pageUrl(route) }))
  } : undefined
}
