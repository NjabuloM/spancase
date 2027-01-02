import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { searchAccessibility } from '../.vitepress/search-accessibility.mjs'

// Simulate upstream edits in memory, using the same pinned components as the build.
for (const [component, before, after, expected] of [
  ['VPHome', 'class="VPHome"', 'class="Home"', 0],
  ['VPNav', 'class="VPNav"', 'class="Nav"', 0],
  ['VPNavBarSearchButton', ':aria-label=', ':title=', 0],
  ['VPLocalSearchBox', 'role="button"', 'role="dialog"', 0],
  ['VPLocalSearchBox', 'class="back-button"', 'class="close-button"', 0],
  ['VPLocalSearchBox', 'class="results"', 'class="no-results"', 2],
  ['VPLocalSearchBox', '<kbd :aria-label=', '<kbd :title=', 3]
]) {
  test(`${component} reports a changed accessibility target: ${before}`, () => {
    const id = import.meta.resolve(`vitepress/dist/client/theme-default/components/${component}.vue`)
    const source = readFileSync(new URL(id), 'utf8')
    assert.doesNotThrow(() => searchAccessibility.transform(source, id))
    assert.throws(() => searchAccessibility.transform(source.replace(before, after), id),
      new RegExp(`${component}\\.vue: expected .*found ${expected}$`))
  })
}
