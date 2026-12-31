import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { site } from '../.vitepress/discovery.mjs'

const queries = [
  ['replay', 'guide/replay.html#offline-replay'],
  ['TOO_MANY_CALLS', 'guide/getting-started.html#why-the-second-lookup-triggers-too-many-calls'],
  ['REPLAY_TOOL_MISMATCH', 'concepts/matching.html#investigate-replay-tool-mismatch'],
  ['NOT_EVALUATED', 'guide/contracts.html#why-a-rule-returns-not-evaluated']
]

export async function checkSearch(home) {
  const browser = await chromium.launch({ channel: 'chrome' })
  try {
    const page = await browser.newPage()
    page.setDefaultTimeout(8000)
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    await page.goto(home.href, { waitUntil: 'networkidle' })
    const trigger = page.locator('#local-search button')
    await trigger.focus()
    await page.keyboard.press('Control+k')
    const dialog = page.getByRole('dialog', { name: 'Search' })
    const input = dialog.getByRole('searchbox', { name: 'Search' })
    const results = dialog.getByRole('option')
    const empty = dialog.locator('.no-results')
    await input.waitFor()
    await page.locator('#localsearch-input:focus').waitFor()

    // An empty-state response confirms that the lazy index is ready.
    await input.fill('zqxwvvjx')
    await empty.waitFor()
    assert.match(await empty.innerText(), /No results for "zqxwvvjx"/)
    console.log(await empty.innerText())
    const requests = []
    const record = request => requests.push(request.url())
    page.on('request', record)
    await page.context().setOffline(true)
    for (const [query, target] of queries) {
      await input.fill('')
      await results.first().waitFor({ state: 'hidden' })
      await input.fill(query)
      await results.first().waitFor()
      const top = await results.evaluateAll(nodes => nodes.slice(0, 3).map(node => node.href))
      const rank = top.indexOf(new URL(target, home).href) + 1
      assert.ok(rank, `${query} did not reach ${target} in the top three: ${top}`)
      console.log(`${query} → #${rank} ${target}`)
      if (top.length > 1) {
        await page.keyboard.press('ArrowDown')
        assert.equal(await results.nth(1).getAttribute('aria-selected'), 'true')
        await page.keyboard.press('ArrowUp')
        assert.equal(await results.first().getAttribute('aria-selected'), 'true')
      }
    }
    await page.keyboard.press('Escape')
    await input.waitFor({ state: 'hidden' })
    await page.locator('#local-search button:focus').waitFor()
    page.off('request', record)
    assert.deepEqual(requests, [])

    // Following a result can load a guide. Check its fragment and updated metadata.
    await page.context().setOffline(false)
    await page.keyboard.press('/')
    assert.equal(await input.inputValue(), '')
    const [query, target] = queries[0]
    await input.fill(query)
    const link = new URL(target, home)
    await results.first().waitFor()
    const index = (await results.evaluateAll(nodes => nodes.map(node => node.href))).indexOf(link.href)
    assert.ok(index >= 0)
    for (let i = 0; i < index; i++) await page.keyboard.press('ArrowDown')
    await page.keyboard.press('Enter')
    await page.waitForURL(link.href)
    await page.locator(link.hash).waitFor()
    const canonical = new URL(link.pathname, site).href
    assert.equal(await page.locator('link[rel="canonical"]').getAttribute('href'), canonical)
    assert.equal(await page.locator('meta[property="og:url"]').getAttribute('content'), canonical)
    assert.deepEqual(errors, [])
  } finally {
    await browser.close()
  }
}
