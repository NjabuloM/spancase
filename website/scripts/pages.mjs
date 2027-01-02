import assert from 'node:assert/strict'
import { setTimeout as delay } from 'node:timers/promises'
import { chromium } from 'playwright-core'
import { checkDemo } from './demo.mjs'
import { checkSearch } from './search.mjs'
import { stable } from '../.vitepress/catalog.mjs'
import { revision, site } from '../.vitepress/discovery.mjs'

const routes = ['', 'guide/getting-started.html', 'guide/replay.html']

async function checkRedirect(url) {
  const http = new URL(url)
  http.protocol = 'http:'
  const result = await fetch(http, { redirect: 'manual', signal: AbortSignal.timeout(15000) })
  assert.ok([301, 302, 307, 308].includes(result.status), `Expected an HTTPS redirect from ${http}`)
  assert.equal(result.headers.get('location'), url.href, `Redirect changed the host or path for ${http}`)
}

function monitorPage(page, live) {
  const problems = new Set()
  page.on('pageerror', error => problems.add(error.message))
  page.on('console', message => {
    if (/mixed content/i.test(message.text())) problems.add(message.text())
  })
  page.on('request', request => {
    if (live && request.url().startsWith('http:')) problems.add(request.url())
  })
  page.on('requestfailed', request => {
    if (request.resourceType() === 'document') return // Navigation is checked directly.
    const reason = request.failure()?.errorText ?? 'Request failed'
    // Chrome cancels speculative VitePress downloads when we leave a guide.
    if (reason === 'net::ERR_ABORTED' && request.headers()['sec-purpose'] === 'prefetch') return
    problems.add(`${reason} ${request.url()}`)
  })
  page.on('response', response => {
    if (!response.ok() && response.status() >= 400 && response.request().resourceType() !== 'document') {
      problems.add(`${response.status()} ${response.url()}`)
    }
  })
  return function checkResources() {
    assert.deepEqual([...problems], [], 'Page errors, mixed content or failed resources')
  }
}

// Exercise a failure with no HTTP response against the local build only.
async function checkStylesheetFailure(browser, home) {
  const page = await browser.newPage()
  const check = monitorPage(page, false)
  let stylesheet
  await page.route('**/*.css', route => {
    stylesheet = route.request().url()
    return route.abort('connectionreset')
  }, { times: 1 })
  await page.goto(home.href)
  assert.ok(stylesheet, 'Expected a stylesheet request to abort')
  assert.throws(check, { code: 'ERR_ASSERTION', actual: [`net::ERR_CONNECTION_RESET ${stylesheet}`] })
  console.log('Rejected a stylesheet connection reset without an HTTP response')
}

export async function checkPagesDeployment(home) {
  const live = home.protocol === 'https:'
  const browser = await chromium.launch({ channel: 'chrome' })
  try {
    const page = await browser.newPage()
    page.setDefaultTimeout(10000)
    const checkResources = monitorPage(page, live)
    for (const route of routes) {
      const url = new URL(route, home)
      if (live) await checkRedirect(url)
      for (const visit of [() => page.goto(url.href), () => page.reload()]) {
        const response = await visit()
        assert.equal(response.status(), 200, url.href)
        assert.equal(page.url(), url.href)
        await page.locator(route ? '.vp-doc h1' : '.VPHero').first().waitFor()
        assert.equal(await page.locator('link[rel="canonical"]').getAttribute('href'), new URL(route, site).href)
        if (revision) {
          assert.equal(await page.locator('meta[name="spancase-revision"]').getAttribute('content'), revision, url.href)
        }
      }
      console.log(`Verified direct visit and refresh at ${url}`)
    }

    const missing = new URL('guide/intentional-404.html', home)
    assert.equal((await page.goto(missing.href)).status(), 404, missing.href)
    const back = page.locator('.NotFound a.link')
    assert.equal(await back.getAttribute('href'), home.pathname, '404 recovery must preserve the base path')
    await back.click()
    await page.locator('.VPHero').waitFor()
    assert.equal(page.url(), home.href)
    await page.locator('.VPHero').getByRole('link', { name: 'Get started' }).click()
    await page.waitForURL(new URL(routes[1], home).href)
    await page.getByRole('link', { name: 'release installation instructions' }).click()
    await page.waitForURL(new URL(`releases/${stable}.html#installation-and-coordinates`, home).href)
    await page.locator('#installation-and-coordinates').waitFor()
    checkResources()
    console.log(`Verified HTTP 404 and recovery to ${home} for ${revision ?? 'local preview'}`)
    if (!live) await checkStylesheetFailure(browser, home)
  } finally {
    await browser.close()
  }
}

if (process.argv.includes('--live')) {
  assert.ok(revision, 'Set DOCS_REVISION to the trusted main commit')
  assert.equal(process.env.DOCS_LIVE_URL, site.href, 'Pages must report the configured HTTPS URL')
  // Allow for edge propagation, without accepting a stale but healthy site.
  for (let attempt = 1; ; attempt++) {
    try {
      await checkPagesDeployment(site)
      await checkSearch(site)
      await checkDemo(site)
      break
    } catch (error) {
      if (attempt === 3) throw error
      console.warn(`Attempt ${attempt} failed: ${error.message}. Retrying in 20 seconds.`)
      await delay(20000)
    }
  }
}
