import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { parse } from 'parse5'
import { preview } from 'vite'
import config from '../.vitepress/config.mjs'
import { production, site as publicSite } from '../.vitepress/discovery.mjs'
import { pages, release, repo, sourceUrl, stable, tag } from '../.vitepress/catalog.mjs'
import { releaseKind } from './release.mjs'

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
  assert.equal(findClass(run, 'sc-timeline').childNodes.filter(node => node.tagName === 'li').length, 8)
  for (const expected of ['8 events', 'Example Customer', 'count("one-lookup", tool(LOOKUP), 1, 1)']) {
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

// Keep each snippet with its h2, including code tabs and nested subsections.
function guideSections(guide) {
  const sections = new Map()
  let section
  function visit(node) {
    if (node.tagName === 'h2') {
      section = []
      sections.set(attr(node, 'id'), section)
    } else if (section && (node.tagName === 'pre' || node.tagName === 'code')) {
      section.push(node)
      return
    }
    for (const child of node.childNodes ?? []) visit(child)
  }
  const content = findClass(guide, 'vp-doc')
  assert.ok(content, 'Missing guide content')
  visit(content)
  return sections
}

function snippet(sections, step, language) {
  const block = sections.get(step)?.find(node =>
    node.tagName === 'pre' && hasClass(node.parentNode, `language-${language}`))
  assert.ok(block, `Missing ${language} block in ${step}`)
  return block
}

const run = '_1-run-both-tests'
const fail = '_2-make-the-lookup-fail'
const restore = '_3-restore-the-passing-run'

function checkGuide(sections) {
  const code = (step, language) => pageText(snippet(sections, step, language)).trim()
  const clone = `git clone --branch ${tag} --depth 1 ${repo}.git`
  const test = '-pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test'
  for (const [shell, wrapper] of [['bash', './mvnw'], ['powershell', '.\\mvnw.cmd']]) {
    assert.equal(code(run, shell), `${clone}\ncd spancase\n${wrapper} ${test}`, `Incorrect initial run for ${shell}`)
    assert.equal(code(fail, shell), `${wrapper} -o ${test}`, `Incorrect offline run for ${shell}`)
    assert.equal(code('use-spancase-in-your-project', shell), `${wrapper} clean install`, `Incorrect install for ${shell}`)
  }
  assert.match(code(run, 'text'), /^REPLAY  v2\b/m)
  assert.match(code(run, 'text'), /Tests run: 2, Failures: 0, Errors: 0, Skipped: 0\b/)
  assert.equal(code(fail, 'java'), 'var model = new LocalModel("42", "42");')
  assert.match(code(fail, 'text'), /one-lookup ==> expected: <PASSED> but was: <FAILED>/)
  assert.match(code(fail, 'text'), /Tests run: 2, Failures: 1, Errors: 0, Skipped: 0\b/)
  assert.ok(sections.get(fail).some(node => pageText(node) === 'TOO_MANY_CALLS'),
    'Missing duplicate lookup finding in the failure explanation')
  assert.equal(code(restore, 'java'), 'var model = new LocalModel("42");', 'Restore exactly one lookup')
}

// Repeat the duplicate lookup in the restore step, leaving the original line in the prose.
function checkBrokenRestoration(sections) {
  const broken = new Map(sections)
  const original = snippet(sections, restore, 'java')
  const duplicate = snippet(sections, fail, 'java')
  broken.set(restore, sections.get(restore).map(node => node === original ? duplicate : node))
  assert.throws(() => checkGuide(broken), /Restore exactly one lookup/)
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

async function read(url) {
  const response = await fetch(url, { redirect: 'manual' })
  assert.equal(response.status, 200, `HTTP ${response.status} for ${url.href}`)
  return response.text()
}

function* elementIds(node) {
  const id = attr(node, 'id')
  if (id) yield id
  for (const child of node.childNodes ?? []) yield* elementIds(child)
}

function* assets(node) {
  const src = attr(node, 'src')
  if (src) yield src
  // VitePress emits rel="preload stylesheet" for both CSS files.
  const rel = attr(node, 'rel')?.toLowerCase().split(/\s+/)
  if (node.tagName === 'link' && rel?.some(token => ['stylesheet', 'icon', 'preload', 'modulepreload'].includes(token))) {
    const href = attr(node, 'href')
    assert.ok(href, 'Missing asset URL')
    yield href
  }
  for (const child of node.childNodes ?? []) yield* assets(child)
}

async function checkPages(home) {
  const checked = new Set()
  const site = new Map()
  for (const [route, source] of pages) {
    const url = new URL(route === 'index.md' ? '' : route.replace(/\.md$/, '.html'), home)
    const html = await read(url)
    const document = parse(html)
    for (const asset of assets(document)) {
      const path = new URL(asset, url)
      if (path.origin !== home.origin || checked.has(path.href)) continue
      assert.ok(path.pathname.startsWith(base), `Asset outside ${base}: ${asset} on ${route}`)
      const response = await fetch(path, { method: 'HEAD', redirect: 'manual' })
      assert.equal(response.status, 200, `Missing asset ${asset} on ${route}`)
      checked.add(path.href)
    }
    const links = [...anchors(document)]
    site.set(url.href, { html, document, links, ids: new Set(elementIds(document)) })
    assert.ok(html.includes(`href="${base}mark.svg"`), `Missing favicon on ${route}`)
    assert.ok(links.some(link => link.href === sourceUrl(source)), `Missing source on ${route}`)
    assert.ok(links.some(link => link.href === release && link.label === `Stable ${tag}`), `Missing release on ${route}`)
    assert.doesNotMatch(pageText(document), /__STABLE__|Prepared for release|the intended tag is/i)
    for (const { href } of links) {
      if (href === sourceUrl(source) || href === sourceUrl('docs/releasing.md')) continue
      if (href.startsWith(`${repo}/blob/`) || href.startsWith(`${repo}/tree/`)) {
        const [kind, ref, ...path] = new URL(href).pathname.slice(new URL(repo).pathname.length + 1).split('/')
        assert.equal(ref, tag, `Unpinned repository link on ${route}: ${href}`)
        assert.equal(kind, releaseKind(decodeURIComponent(path.join('/'))), `Wrong repository link type on ${route}: ${href}`)
      }
    }
  }

  for (const [url, { links }] of site) {
    for (const { href } of links) {
      const target = new URL(href, url)
      if (target.origin !== home.origin) continue
      const id = decodeURIComponent(target.hash.slice(1))
      target.hash = ''
      target.search = ''
      const destination = site.get(target.href)
      assert.ok(destination, `Unexpected site destination ${href} on ${url}`)
      if (id) assert.ok(destination.ids.has(id), `Missing anchor ${href} on ${url}`)
    }
  }
  console.log(`Verified ${checked.size} local assets`)
  return site
}

function headTags(document) {
  const html = document.childNodes.find(node => node.tagName === 'html')
  return html.childNodes.find(node => node.tagName === 'head').childNodes
}

async function checkDiscovery(home, site) {
  const titles = new Set()
  const descriptions = new Set()
  const canonical = []
  const image = new URL('social.png', publicSite)
  for (const [url, { document }] of site) {
    const tags = headTags(document)
    const expected = new URL(new URL(url).pathname, publicSite).href
    const meta = key => tags.filter(node => node.tagName === 'meta' &&
      (attr(node, 'name') ?? attr(node, 'property')) === key).map(node => attr(node, 'content'))
    const links = tags.filter(node => attr(node, 'rel') === 'canonical')
    assert.deepEqual(links.map(node => attr(node, 'href')), [expected], url)
    canonical.push(expected)
    const title = tags.filter(node => node.tagName === 'title').map(pageText)
    const description = meta('description')
    assert.ok(title.length === 1 && title[0].trim() && !titles.has(title[0]), `Missing or repeated title: ${url}`)
    assert.ok(description.length === 1 && description[0].trim() && !descriptions.has(description[0]),
      `Missing or repeated description: ${url}`)
    titles.add(title[0])
    descriptions.add(description[0])
    assert.deepEqual(meta('robots'), production ? [] : ['noindex'], url)
    assert.deepEqual(meta('og:title'), title, url)
    assert.deepEqual(meta('og:description'), description, url)
    assert.deepEqual(meta('og:url'), [expected], url)
    assert.deepEqual(meta('og:image'), [image.href], url)
    const alt = meta('og:image:alt')
    assert.ok(alt.length === 1 && alt[0]?.trim(), `Missing or repeated image description: ${url}`)
    assert.deepEqual(meta('twitter:card'), ['summary_large_image'], url)
  }

  const card = await fetch(new URL(image.pathname, home))
  assert.equal(card.status, 200)
  assert.equal(card.headers.get('content-type'), 'image/png')
  const png = Buffer.from(await card.arrayBuffer())
  assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a')
  assert.deepEqual([png.readUInt32BE(16), png.readUInt32BE(20)], [1200, 630])
  const error = headTags(parse(await read(new URL('404.html', home))))
  assert.ok(error.some(node => attr(node, 'name') === 'robots' && attr(node, 'content') === 'noindex'))
  assert.ok(!error.some(node => attr(node, 'rel') === 'canonical'))
  const sitemap = await fetch(new URL('sitemap.xml', home))
  assert.equal(sitemap.status, production ? 200 : 404)
  if (production) {
    const locations = Array.from((await sitemap.text()).matchAll(/<loc>([^<]+)<\/loc>/g), match => match[1])
    assert.deepEqual(locations.sort(), canonical.sort(), 'Sitemap must contain every public URL exactly once')
  }
  console.log(`Verified ${production ? 'production sitemap' : 'noindex preview'}, metadata and image for ${publicSite.href}`)
}

async function checkSite(home) {
  const site = await checkPages(home)
  await checkDiscovery(home, site)
  const guide = new URL('guide/getting-started.html', home)
  const { html: homeHtml, document: homepage, links: homeLinks } = site.get(home.href)
  assert.ok(homeLinks.some(link => link.href ===
    'https://njabulo.hashnode.dev/your-ai-agent-got-the-right-answer-would-your-test-catch-a-duplicate-tool-call'))
  const { html: guideHtml, document: guidePage } = site.get(guide.href)
  for (const menu of ['VPSidebar', 'sc-browse']) {
    const navigation = findClass(guidePage, menu)
    assert.ok(navigation, `Missing guide navigation: ${menu}`)
    const destinations = new Set([...anchors(navigation)].map(link => new URL(link.href, guide).href))
    for (const url of site.keys()) {
      if (url !== home.href) assert.ok(destinations.has(url), `Missing ${url} in ${menu}`)
    }
  }
  checkExample(homepage)
  checkReversedResults(homeHtml)
  const sections = guideSections(guidePage)
  checkGuide(sections)
  checkBrokenRestoration(sections)
  for (const status of ['PASSED', 'FAILED', 'SKIPPED', 'NOT_EVALUATED']) {
    assert.ok(guideHtml.includes(`data-status="${status}"`), `Missing contract result: ${status}`)
  }
  assert.ok(homeHtml.includes(`src="${base}mark.svg"`), 'Missing logo')
  assert.match(await read(new URL('mark.svg', home)), /<svg/)

  const page = path => site.get(new URL(path + '.html', home).href)
  const chart = findClass(page('architecture/overview').document, 'sc-flow')
  assert.ok(chart && pageText(chart).includes('baseline.json'), 'Missing architecture diagram')
  const example = page('examples/customer-lookup')
  assert.doesNotMatch(pageText(example.document), /-SNAPSHOT/)
  for (const entry of [example, site.get(guide.href)]) {
    const xml = findClass(entry.document, 'language-xml')
    assert.ok(xml && pageText(xml).split(`<version>${stable}</version>`).length === 3,
      'Expected both integration dependencies at the stable version')
  }
  for (const file of ['examples/customer-lookup/pom.xml', '.github/workflows/build.yml',
    'examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java#L116']) {
    assert.ok(example.links.some(link => link.href === `${repo}/blob/${tag}/${file}`), `Missing example link: ${file}`)
  }
  const fixture = 'spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl'
  assert.ok(page('guide/replay').links.some(link => link.href === `${repo}/blob/${tag}/${fixture}`), 'Missing replay fixture')
  assert.ok(page(`releases/${stable}`).links.some(link => link.href === release && link.label.includes('Released')))

  for (const [section, fragment] of [['navigation', ''], ['resources', '#use-spancase-in-your-project']]) {
    assert.ok(homeLinks.some(link => link.section === section && new URL(link.href, home).href === guide.href + fragment),
      `Missing guide link in homepage ${section}`)
  }
  const action = label => homeLinks.find(link => link.section === 'hero' && link.label === label)?.href
  assert.equal(action('Get started'), guide.pathname)
  assert.equal(action('Run this example'), guide.pathname)
  assert.equal(action('View on GitHub'), repo)
  console.log(`Verified ${site.size} pages, walkthrough, links, fragments, source and ${tag} at ${home.href}`)
}

const server = await preview({
  configFile: false,
  appType: 'mpa',
  base,
  // After static assets and HTML rewrites, serve the actual Pages error document.
  plugins: [{
    name: 'pages-404',
    configurePreviewServer(server) {
      return () => server.middlewares.use((req, res, next) => {
        const path = new URL(req.url, 'http://localhost').pathname
        if (!req.headers.accept?.includes('text/html') || existsSync(join('.vitepress/dist', path))) return next()
        res.writeHead(404, { 'Content-Type': 'text/html; charset=utf-8' })
        res.end(readFileSync('.vitepress/dist/404.html'))
      })
    }
  }],
  build: { outDir: '.vitepress/dist' },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true }
})

if (process.argv.some(arg => ['--check', '--demo', '--search', '--pages', '--accessibility'].includes(arg))) {
  try {
    const home = new URL(server.resolvedUrls.local[0])
    if (process.argv.includes('--check')) await checkSite(home)
    if (process.argv.includes('--accessibility')) {
      const { checkAccessibility } = await import('./accessibility.mjs')
      await checkAccessibility(home)
    }
    if (process.argv.includes('--pages')) {
      const { checkPagesDeployment } = await import('./pages.mjs')
      await checkPagesDeployment(home)
    }
    if (process.argv.includes('--demo')) {
      const { checkDemo } = await import('./demo.mjs')
      await checkDemo(home)
    }
    if (process.argv.includes('--search')) {
      const { checkSearch } = await import('./search.mjs')
      await checkSearch(home)
    }
  } finally {
    await server.close()
  }
} else {
  server.printUrls()
}
