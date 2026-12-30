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

function attr(node, name) {
  return node.attrs?.find(item => item.name === name)?.value
}

function hasClass(node, name) {
  return attr(node, 'class')?.split(/\s+/).includes(name)
}

function findClass(node, name) {
  if (hasClass(node, name)) return node
  for (const child of node.childNodes ?? []) {
    const match = findClass(child, name)
    if (match) return match
  }
}

function checkExample(homepage) {
  const run = findClass(homepage, 'sc-run')
  assert.ok(run, 'Missing customer lookup example')
  const example = pageText(run)
  assert.equal(example.match(/lookup_customer\("42"\)/g)?.length, 2, 'Expected two customer lookups')
  for (const expected of ['8 events · 3 shown', 'Example Customer', 'count("one-lookup", tool(LOOKUP), 1, 1)']) {
    assert.ok(example.includes(expected), `Missing static example text: ${expected}`)
  }

  const summary = findClass(run, 'sc-summary')
  assert.ok(summary, 'Missing customer lookup results')
  const paragraphs = summary.childNodes.filter(node => node.tagName === 'p')
  function checkResult(message, status, label) {
    const row = paragraphs.find(node => pageText(node).includes(message))
    assert.ok(row, `Missing result for "${message}"`)
    const badge = findClass(row, 'sc-label')
    assert.ok(badge, `Missing badge for "${message}"`)
    assert.equal(attr(badge, 'data-status'), status, `Expected ${status} for "${message}"`)
    assert.equal(pageText(badge).trim(), label, `Wrong label for "${message}"`)
  }
  checkResult('expected name', 'PASSED', 'Passed')
  checkResult('one-lookup', 'FAILED', 'Failed')
  assert.ok(paragraphs.some(node => !findClass(node, 'sc-label') && pageText(node).includes('TOO_MANY_CALLS')),
    'Missing TOO_MANY_CALLS in the failure explanation')
}

// Swap the complete badges in a throwaway DOM. Both words still appear on the page.
function checkReversedResults(html) {
  const copy = parse(html)
  const summary = findClass(findClass(copy, 'sc-run'), 'sc-summary')
  const badges = summary.childNodes.map(node => findClass(node, 'sc-label')).filter(Boolean)
  assert.equal(badges.length, 2, 'Expected an answer result and a contract result')
  const [first, second] = badges
  const left = first.parentNode.childNodes
  const right = second.parentNode.childNodes
  left[left.indexOf(first)] = second
  right[right.indexOf(second)] = first
  assert.throws(() => checkExample(copy), { code: 'ERR_ASSERTION', expected: 'PASSED', actual: 'FAILED' })
}

function checkGuide(guide) {
  const text = pageText(guide)
  const clone = 'git clone --branch v0.1.0 --depth 1 https://github.com/NjabuloM/spancase.git'
  const test = '-pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test'
  for (const wrapper of ['./mvnw', '.\\mvnw.cmd']) {
    assert.ok(text.includes(`${clone}\ncd spancase\n${wrapper} ${test}`), `Missing initial run for ${wrapper}`)
    assert.ok(text.includes(`${wrapper} -o ${test}`), `Missing cached run for ${wrapper}`)
    assert.ok(text.includes(`${wrapper} clean install`), `Missing local installation for ${wrapper}`)
  }
  for (const expected of [
    'REPLAY  v2', 'Tests run: 2, Failures: 0', 'Tests run: 2, Failures: 1',
    'var model = new LocalModel("42", "42");', 'var model = new LocalModel("42");',
    'one-lookup ==> expected: <PASSED> but was: <FAILED>', 'TOO_MANY_CALLS'
  ]) {
    assert.ok(text.includes(expected), `Missing walkthrough step: ${expected}`)
  }
}

function* anchors(node, section) {
  if (node.tagName === 'nav') section = 'navigation'
  if (hasClass(node, 'VPHero')) section = 'hero'
  if (hasClass(node, 'sc-resources')) section = 'resources'
  if (node.tagName === 'a') {
    const href = attr(node, 'href')?.trim()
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
  const guidePage = parse(guideHtml)
  checkExample(homepage)
  checkReversedResults(homeHtml)
  checkGuide(guidePage)
  assert.ok(homeHtml.includes(`src="${base}mark.svg"`), 'Missing logo')
  for (const status of ['PASSED', 'FAILED', 'SKIPPED', 'NOT_EVALUATED']) {
    assert.ok(guideHtml.includes(`data-status="${status}"`), `Missing contract result: ${status}`)
  }
  assert.match(await read(new URL('mark.svg', home)), /<svg/)

  const checked = new Set([home.href, guide.href])
  const homeLinks = [...anchors(homepage)]
  const pages = [
    [home, homeHtml, homeLinks],
    [guide, guideHtml, anchors(guidePage)]
  ]
  for (const [source, html, pageLinks] of pages) {
    assert.ok(html.includes(`href="${base}mark.svg"`), `Missing favicon on ${source.pathname}`)
    for (const { href } of pageLinks) {
      const target = new URL(href, source)
      if (target.origin !== home.origin || target.protocol !== home.protocol) continue
      if (target.pathname === guide.pathname && target.hash) {
        assert.ok(guideHtml.includes(`id="${target.hash.slice(1)}"`), `Missing guide anchor for ${href}`)
      }
      target.hash = ''
      assert.ok(target.pathname.startsWith(base), `${href} on ${source.pathname} escapes ${base}`)
      if (!checked.has(target.href)) {
        await read(target, source)
        checked.add(target.href)
      }
    }
  }
  for (const [section, fragment] of [['navigation', ''], ['resources', '#use-spancase-in-your-project']]) {
    assert.ok(homeLinks.some(link => link.section === section && new URL(link.href, home).href === guide.href + fragment),
      `Missing guide link in homepage ${section}`)
  }
  const repo = 'https://github.com/NjabuloM/spancase'
  const action = label => homeLinks.find(link => link.section === 'hero' && link.label === label)?.href
  assert.equal(action('Get started'), guide.pathname)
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
