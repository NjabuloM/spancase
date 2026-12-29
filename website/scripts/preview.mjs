import assert from 'node:assert/strict'
import { parse } from 'parse5'
import { preview } from 'vite'
import config from '../.vitepress/config.mjs'

const { base } = config

function* anchors(node, section) {
  const attr = name => node.attrs?.find(item => item.name === name)?.value
  if (node.tagName === 'nav') section = 'navigation'
  if (attr('class')?.split(/\s+/).includes('VPHero')) section = 'hero'
  if (node.tagName === 'a' && attr('href') !== undefined) {
    yield { href: attr('href'), section }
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
  assert.ok(homeHtml.includes(`src="${base}mark.svg"`), 'Missing logo')
  for (const status of ['PASSED', 'FAILED', 'SKIPPED', 'NOT_EVALUATED']) {
    assert.ok(guideHtml.includes(`data-status="${status}"`), `Missing contract result: ${status}`)
  }
  assert.match(guideHtml, /TOO_MANY_CALLS/)
  assert.match(await read(new URL('mark.svg', home)), /<svg/)

  const checked = new Set([home.href, guide.href])
  const guideLinks = new Set()
  for (const [source, html] of [[home, homeHtml], [guide, guideHtml]]) {
    assert.ok(html.includes(`href="${base}mark.svg"`), `Missing favicon on ${source.pathname}`)
    for (const { href, section } of anchors(parse(html))) {
      const target = new URL(href, source)
      if (target.origin !== home.origin || target.protocol !== home.protocol) continue
      target.hash = ''
      assert.ok(target.pathname.startsWith(base), `${href} on ${source.pathname} escapes ${base}`)
      if (source === home && target.href === guide.href) guideLinks.add(section)
      if (!checked.has(target.href)) {
        await read(target, source)
        checked.add(target.href)
      }
    }
  }
  for (const section of ['hero', 'navigation']) {
    assert.ok(guideLinks.has(section), `Missing guide link in homepage ${section}`)
  }
  console.log(`Verified home, nested guide, internal links and logo at ${home.href}`)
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
