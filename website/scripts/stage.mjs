import { copyFileSync, existsSync, mkdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { pages, stable, tag } from '../.vitepress/catalog.mjs'

const root = realpathSync(fileURLToPath(new URL('../../', import.meta.url)))
const staging = resolve(root, 'website/.staging')
const files = new Map()
const assets = ['mark.svg', 'social.png'].map(name => [`public/${name}`, `website/src/public/${name}`])
for (const [route, source] of [...pages, ...assets]) {
  const input = resolve(root, source)
  const output = resolve(staging, route)
  if (!input.startsWith(root + sep) || !output.startsWith(staging + sep)) {
    throw new Error(`Unexpected catalogue path: ${source} -> ${route}`)
  }
  files.set(input, output)
}

// The original Markdown must also work when copied directly from GitHub.
export function checkGuideRelease(content) {
  const update = `Update website/src/guide/getting-started.md to match ${tag} in .vitepress/catalog.mjs.`
  const stale = content.match(/\bv\d+\.\d+\.\d+(?:-[\w.-]+)?|__STABLE__/g)?.find(value => value !== tag)
  if (stale) throw new Error(`${update} Found "${stale}".`)
  for (const [value, count] of [
    [`git clone --branch ${tag} `, 2],
    [`<version>${stable}</version>`, 2],
    [`(../../../docs/releases/${stable}.md#installation-and-coordinates)`, 1]
  ]) {
    if (content.split(value).length - 1 !== count) {
      throw new Error(`${update} Expected ${count} occurrence(s) of "${value}".`)
    }
  }
}

function copy(input, output) {
  if (realpathSync(input) !== input) throw new Error(`Expected a regular source path: ${input}`)
  mkdirSync(dirname(output), { recursive: true })
  if (!input.endsWith('.md')) return copyFileSync(input, output)
  let content = readFileSync(input, 'utf8')
  if (input === resolve(root, 'website/src/guide/getting-started.md')) checkGuideRelease(content)
  if (!input.startsWith(resolve(root, 'website/src') + sep)) {
    content = content.replace(/^<!-- development-only -->$[\s\S]*?^<!-- end-development-only -->$/gm, '')
    if (/<!-- (?:end-)?development-only -->/.test(content)) throw new Error(`Unpaired development marker in ${input}`)
  }
  writeFileSync(output, content)
}

export function stage() {
  if (existsSync(staging) && realpathSync(staging) !== staging) throw new Error('Unexpected staging path')
  rmSync(staging, { recursive: true, force: true })
  for (const [input, output] of files) copy(input, output)
}

export function watchSources(server) {
  server.watcher.add([...files.keys()])
  function update(path) {
    const input = resolve(path)
    const output = files.get(input)
    if (output) copy(input, output)
  }
  server.watcher.on('add', update).on('change', update)
}

if (import.meta.main) stage()
