import assert from 'node:assert/strict'
import { parse } from 'parse5'
import { preview } from 'vite'
import config from '../.vitepress/config.mjs'

const { base } = config

// Inspect the static page without counting strings in hydration scripts.
function pageText(node) {
  if (['script', 'style'].includes(node.tagName)) return ''
  return node.value ?? (node.childNodes ?? []).map(pageText).join('')
}

function* anchors(node, section) {
  const attr = name => node.attrs?.find(item => item.name === name)?.value
  if (node.tagName === 'nav') section = 'navigation'
  if (attr('class')?.split(/\s+/).includes('VPHero')) section = 'hero'
  if (node.tagName === 'a') {
    const href = attr('href')?.trim()
    const label = pageText(node).trim()
    assert.ok(href && href !== '#', `Empty destination for "${label}"`)
    yield { href, section, label }
  }
  for (const child of node.childNodes ?? []) yield* anchors(child, section)
}

async function checkSite(home) {
  const guide = new URL('guide/getting-started.html', home)
  const read = async (url, source) => {
    const response = await fetch(url, { redirect: 'manual' })
    const from = source ? ` linked from ${source.pathname}` : ''
    assert.equal(response.status, 200, `HTTP ${response.status} for ${url.href}${from}`)
    return response.text()
  }

  const homeHtml = await read(home)
  const guideHtml = await read(guide)
  const homepage = parse(homeHtml)
  const example = pageText(homepage)
  assert.equal(example.match(/lookup_customer\("42"\)/g)?.length, 2, 'Expected two customer lookups')
  for (const expected of ['8 events · 3 shown', 'Example Customer', 'Passed', 'Failed',
    'count("one-lookup", tool(LOOKUP), 1, 1)', 'TOO_MANY_CALLS']) {
    assert.ok(example.includes(expected), `Missing static example text: ${expected}`)
  }
  assert.ok(homeHtml.includes(`src="${base}mark.svg"`), 'Missing logo')
  for (const status of ['PASSED', 'FAILED', 'SKIPPED', 'NOT_EVALUATED']) {
    assert.ok(guideHtml.includes(`data-status="${status}"`), `Missing contract result: ${status}`)
  }
  assert.match(guideHtml, /TOO_MANY_CALLS/)
  assert.match(await read(new URL('mark.svg', home)), /<svg/)

  const checked = new Set([home.href, guide.href])
  const homeLinks = [...anchors(homepage)]
  const pages = [
    [home, homeHtml, homeLinks],
    [guide, guideHtml, anchors(parse(guideHtml))]
  ]
  for (const [source, html, pageLinks] of pages) {
    assert.ok(html.includes(`href="${base}mark.svg"`), `Missing favicon on ${source.pathname}`)
    for (const { href } of pageLinks) {
      const target = new URL(href, source)
      if (target.origin !== home.origin || target.protocol !== home.protocol) continue
      target.hash = ''
      assert.ok(target.pathname.startsWith(base), `${href} on ${source.pathname} escapes ${base}`)
      if (!checked.has(target.href)) {
        await read(target, source)
        checked.add(target.href)
      }
    }
  }
  assert.ok(homeLinks.some(link => link.section === 'navigation' && new URL(link.href, home).href === guide.href),
    'Missing guide link in homepage navigation')
  const repo = 'https://github.com/NjabuloM/spancase'
  const action = label => homeLinks.find(link => link.section === 'hero' && link.label === label)?.href
  assert.equal(action('Get started'), `${repo}/blob/v0.1.0/examples/customer-lookup/README.md#run-from-the-repository-root`)
  assert.equal(action('View on GitHub'), repo)
  console.log(`Verified static example, homepage actions, nested guide, internal links and logo at ${home.href}`)
}

const server = await preview({
  configFile: false,
  appType: 'mpa',
  base,
  build: { outDir: '.vitepress/dist' },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true }
})

if (process.argv.includes('--check')) {
  try {
    await checkSite(new URL(server.resolvedUrls.local[0]))
  } finally {
    await server.close()
  }
} else {
  server.printUrls()
}
