import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { repo, stable, tag } from '../.vitepress/catalog.mjs'
import { destination } from './markdown.mjs'
import { checkGuideRelease } from './stage.mjs'

test('GitHub instructions use the stable release before staging', () => {
  const guide = readFileSync(new URL('../src/guide/getting-started.md', import.meta.url), 'utf8')
  checkGuideRelease(guide)
  for (const value of [`--branch ${tag}`, `<version>${stable}</version>`, `releases/${stable}.md`]) {
    const changed = guide.replace(value, value.replace(stable, '0.0.0-SNAPSHOT'))
    assert.throws(() => checkGuideRelease(changed), /Update website\/src\/guide\/getting-started\.md/)
  }
})

test('the release tree determines file and directory links', () => {
  const source = 'docs/architecture.md'
  assert.equal(destination(source, '../pom.xml#L1'), `${repo}/blob/${tag}/pom.xml#L1`)
  assert.equal(destination(source, '../examples/'), `${repo}/tree/${tag}/examples`)
  // This file is present after npm ci but is never part of the released tree.
  assert.throws(() => destination(source, '../website/node_modules/vitepress/package.json'),
    /Missing file or directory at/)
})
