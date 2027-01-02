import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'
import axe from 'axe-core'
import { chromium } from 'playwright-core'

const routes = ['', 'guide/getting-started.html', 'integrations/junit.html', 'guide/contracts.html']

async function scan(page, label) {
  const violations = await page.evaluate(async () => {
    const results = await window.axe.run({ rules: { 'target-size': { enabled: true } } })
    return results.violations.map(({ id, impact, nodes }) => ({
      id, impact, targets: nodes.map(node => node.target.join(' '))
    }))
  })
  const blockers = violations.filter(v => ['serious', 'critical'].includes(v.impact))
  assert.deepEqual(blockers, [], label)
  if (violations.length) console.warn(label, violations)
}

async function checkLayout(page, route, scheme) {
  const result = await page.evaluate(() => {
    const main = document.querySelector('main, [role="main"]')
    const scroll = [...main.querySelectorAll('*')].filter(el =>
      el.clientWidth && el.scrollWidth > el.clientWidth + 1 &&
      ['auto', 'scroll'].includes(getComputedStyle(el).overflowX) &&
      !el.matches('pre, table'))
    const controls = [...main.querySelectorAll('.VPButton, .sc-run label, button.copy')].filter(el => el.getClientRects().length)
    return {
      clipped: controls.filter(el => {
        const box = el.getBoundingClientRect()
        return box.left < -1 || box.right > innerWidth + 1
      }).map(el => el.title || el.textContent.trim()),
      dark: document.documentElement.classList.contains('dark'),
      overflow: document.documentElement.scrollWidth > innerWidth,
      scroll: scroll.map(el => el.className || el.tagName),
      headings: [...main.querySelectorAll('h1,h2,h3,h4,h5,h6')].map(el => Number(el.tagName[1])),
      motion: getComputedStyle(document.documentElement).scrollBehavior,
      missingAlt: document.querySelectorAll('img:not([alt])').length
    }
  })
  assert.equal(result.dark, scheme === 'dark', route)
  assert.equal(result.overflow, false, route)
  assert.deepEqual(result.scroll, [], route)
  assert.deepEqual(result.clipped, [], route)
  assert.equal(result.motion, 'auto', 'Reduced motion should disable smooth scrolling')
  assert.equal(result.missingAlt, 0, route)
  assert.equal(result.headings[0], 1, route)
  assert.ok(result.headings.slice(1).every((level, i) => level > 1 && level <= result.headings[i] + 1),
    `Heading order on ${route}: ${result.headings}`)
  if (route === 'guide/contracts.html') assert.ok(await page.locator('main table tr').count() >= 10)
  if (route === 'integrations/junit.html') assert.ok(await page.locator('main pre').count() >= 4)
}

// Reach each target by keyboard so removing a tab stop cannot silently pass.
async function tabTo(page, selector) {
  for (let tabs = 0; tabs < 65; tabs++) {
    await page.keyboard.press('Tab')
    if (await page.evaluate(s => document.activeElement.matches(s), selector)) {
      await page.waitForFunction(() => {
        const el = document.activeElement
        const box = el.getBoundingClientRect()
        const style = getComputedStyle(el)
        return box.bottom > 0 && box.top < innerHeight && style.outlineStyle !== 'none' &&
          el.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2))
      }, null, { timeout: 2500 }).catch(() => assert.fail(`Focus hidden on ${selector}`))
      return
    }
  }
  assert.fail(`Cannot tab to ${selector}`)
}

async function keyboard(page, home) {
  const press = key => page.keyboard.press(key)
  const menu = '.VPNavBarHamburger'
  await page.goto(home.href, { waitUntil: 'networkidle' })
  await page.addScriptTag({ content: axe.source })
  await tabTo(page, '#local-search button')
  await press('Enter')
  await page.locator('#localsearch-input:focus').waitFor()
  await page.keyboard.type('replay')
  await page.getByRole('option').first().waitFor()
  await scan(page, 'Search dialog')
  await press('Escape')
  await page.locator('#local-search button:focus').waitFor()
  await tabTo(page, menu)
  await press('Enter')
  await tabTo(page, '#VPNavScreen a')
  await scan(page, 'Mobile navigation')
  await tabTo(page, '#VPNavScreen [role=switch]')
  await press('Space')
  await page.locator('html.dark').waitFor()
  await press('Escape')
  await page.locator('#VPNavScreen').waitFor({ state: 'hidden' })
  assert.equal(await page.locator(menu + ':focus').count(), 1)
  await press('Enter')
  await tabTo(page, '.VPHero .VPButton')
  assert.equal(await page.locator(menu).getAttribute('aria-expanded'), 'false')
  await tabTo(page, '.sc-run input:checked')
  await press('ArrowRight')
  assert.match(await page.getByRole('status').textContent(), /passed on replay/)
  await press('ArrowLeft')
  assert.match(await page.getByRole('status').textContent(), /second lookup failed/)

  await page.goto(new URL(routes[1], home).href, { waitUntil: 'networkidle' })
  await tabTo(page, '.VPLocalNav .menu')
  await press('Enter')
  await tabTo(page, '#VPSidebarNav .item')
  await press('Escape')
  await page.locator('.VPLocalNav .menu:focus').waitFor()
  await page.reload({ waitUntil: 'networkidle' })
  await tabTo(page, '.VPSkipLink')
  await press('Enter')
  await page.locator('#VPContent:focus').waitFor()
  // Observe the real copy handler without overwriting the operator's clipboard.
  await page.evaluate(() => Object.defineProperty(navigator.clipboard, 'writeText', {
    value: async text => { window.copied = text }
  }))
  await tabTo(page, 'main button.copy')
  await press('Enter')
  assert.match(await page.evaluate(() => window.copied), /-Dtest=CustomerWorkflowTest/)
  await tabTo(page, '.pager-link.next')
  await press('Enter')
  await page.waitForURL(new URL('concepts/events.html', home).href)
  console.log('Verified keyboard search, menus, focus return, theme, scenario, skip link, copy and next guide')
}

export async function checkAccessibility(home) {
  const browser = await chromium.launch({ channel: 'chrome' })
  try {
    const mobile = await browser.newPage({ viewport: { width: 320, height: 800 }, colorScheme: 'light', reducedMotion: 'reduce' })
    mobile.setDefaultTimeout(7000)
    await keyboard(mobile, home)
    await mobile.close()

    await mkdir('audit', { recursive: true })
    for (const colorScheme of ['light', 'dark']) {
      for (const width of [320, 768, 1440]) {
        const page = await browser.newPage({ viewport: { width, height: 900 }, colorScheme, reducedMotion: 'reduce' })
        for (const route of routes) {
          await page.goto(new URL(route, home).href)
          await page.evaluate(() => document.fonts.ready)
          await page.addScriptTag({ content: axe.source })
          const label = `${width}px ${colorScheme} ${route || 'home'}`
          await checkLayout(page, route, colorScheme)
          await scan(page, label)
          if (!route && width !== 768) {
            await page.screenshot({ path: `audit/home-${width}-${colorScheme}.png`, fullPage: true })
          }
          console.log(`Checked ${label}`)
        }
        await page.close()
      }
    }
  } finally {
    await browser.close()
  }
}
