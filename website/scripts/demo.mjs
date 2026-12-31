import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { repo, tag } from '../.vitepress/catalog.mjs'

const testFile = `${repo}/blob/${tag}/examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java`
const original = 'Use lookup_customer once for customer ID 42. Give only the name.'
const revised = 'Find customer 42 with exactly one lookup_customer call. Return the name only.'
const duplicate = {
  label: 'Duplicate lookup', lines: 'L116-L130', prompt: revised,
  statuses: ['PASSED', 'FAILED'], announcement: /second lookup failed/,
  finding: /one-lookup.*TOO_MANY_CALLS.*event 4/
}
const steps = [duplicate, {
  label: 'Correct lookup', lines: 'L65-L71', prompt: original,
  statuses: ['PASSED', 'PASSED'], announcement: /passed on replay/,
  finding: /All six contracts passed.*Offline replay/
}, {
  label: 'Incorrect ID', lines: 'L89-L104', prompt: revised,
  statuses: ['FAILED'], announcement: /Approval rejected/,
  finding: /correct-customer.*ARGUMENT_SCHEMA_VIOLATION.*Approval rejected.*stub had already run.*wrong-id.*v1.*selected/
}, {
  label: 'Revised prompt', lines: 'L81-L87', prompt: revised,
  statuses: ['PASSED', 'PASSED'], announcement: /Two model requests changed/,
  finding: /All six contracts passed.*2 × MODEL_REQUEST_DRIFT.*Elapsed time may vary.*v1.*selected/
}, duplicate]

async function checkRun(run, step) {
  const twice = step === duplicate
  const wrong = step.label === 'Incorrect ID'
  const answer = wrong ? 'Unknown customer' : 'Example Customer'
  const prompt = step.prompt === original ? 'Original prompt' : 'Revised prompt'
  assert.match(await run.locator('figcaption').innerText(), /Simulation · Synthetic data/)
  assert.equal(await run.locator('.sc-prompt').innerText(), step.prompt)
  assert.equal(await run.locator('.sc-counts').innerText(), twice
    ? '8 events · 2 model calls · 2 tool calls'
    : '6 events · 2 model calls · 1 tool call')
  assert.equal(await run.locator('ol').getAttribute('start'), '0')
  assert.deepEqual(await run.locator('li span').allTextContents(), [
    'Model request', 'Model response', 'Tool call', 'Tool result',
    ...(twice ? ['Tool call', 'Tool result'] : []), 'Model request', 'Final answer'
  ])
  assert.deepEqual(await run.locator('li code').allTextContents(), [
    prompt, twice ? 'Requests two lookups' : 'Requests one lookup',
    wrong ? 'lookup_customer("43")' : 'lookup_customer("42")', answer,
    ...(twice ? ['lookup_customer("42")', answer] : []),
    prompt + (twice ? ' + results' : ' + result'), answer
  ])
  assert.equal(await run.locator('li.sc-excess').count(), twice ? 1 : 0)
  if (twice) assert.ok(await run.locator('li').nth(4).evaluate(row => row.classList.contains('sc-excess')))
  const summary = run.locator('.sc-summary')
  assert.deepEqual(await summary.locator('[data-status]').evaluateAll(nodes => nodes.map(n => n.dataset.status)), step.statuses)
  assert.match((await summary.innerText()).replace(/\s+/g, ' '), step.finding)
  assert.equal(await summary.getByText(/answer matches the expected name/).count(), wrong ? 0 : 1)
  const explanation = summary.locator('.sc-note').filter({
    hasText: /walkthrough, reviewPromptChange\(\) checks the returned name\.\s+The linked regression test .*extra call/
  })
  assert.equal(await explanation.isVisible(), twice)
  assert.equal(await summary.locator('.sc-diff').count(), step.label === 'Revised prompt' ? 1 : 0)
  assert.equal(await summary.getByText(/Approval rejected/).count(), wrong ? 1 : 0)
  assert.equal(await run.getByRole('link', { name: 'Read the Java test' }).getAttribute('href'), testFile + '#' + step.lines)
}

export async function checkDemo(home) {
  const browser = await chromium.launch({ channel: 'chrome' })
  try {
    const page = await browser.newPage({ viewport: { width: 320, height: 800 } })
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    await page.goto(home.href, { waitUntil: 'networkidle' })
    const run = page.locator('.sc-run')
    const group = run.getByRole('group', { name: 'Choose a customer lookup scenario' })
    assert.equal(await group.getByRole('radio').count(), 4)
    await group.getByRole('radio', { name: duplicate.label }).focus()
    const activity = []
    page.on('request', request => activity.push(request.url()))
    page.on('framenavigated', frame => activity.push(frame.url()))
    await page.context().setOffline(true)
    for (const [index, step] of steps.entries()) {
      if (index) await page.keyboard.press('ArrowRight')
      const radio = group.getByRole('radio', { name: step.label })
      assert.ok(await radio.isChecked(), step.label)
      assert.ok(await radio.evaluate(input => input === document.activeElement), step.label)
      await checkRun(run, step)
      assert.match(await run.getByRole('status').textContent(), step.announcement)
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), step.label)
    }
    assert.deepEqual(activity, [])
    assert.deepEqual(errors, [])

    const fallback = await browser.newPage({ javaScriptEnabled: false })
    await fallback.goto(home.href)
    const example = fallback.locator('.sc-run')
    await checkRun(example, duplicate)
    await example.getByRole('link', { name: 'Run this example' }).click()
    assert.equal(fallback.url(), new URL('guide/getting-started.html', home).href)
    assert.ok(await fallback.locator('main').getByText('./mvnw', { exact: false }).first().isVisible())
    console.log(`Verified keyboard selection, offline transitions and static example at ${home.href}`)
  } finally {
    await browser.close()
  }
}
