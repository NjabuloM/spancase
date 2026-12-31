import { execFileSync } from 'node:child_process'
import { tag } from '../.vitepress/catalog.mjs'

// Read the tag once per process, including directories. Never infer a released
// path or its GitHub URL type from the potentially newer working tree.
let entries
export function releaseKind(path) {
  if (!entries) {
    let tree
    try {
      tree = execFileSync('git', ['ls-tree', '--full-tree', '-rtz', `refs/tags/${tag}`], {
        cwd: new URL('../../', import.meta.url),
        encoding: 'utf8'
      })
    } catch (cause) {
      throw new Error(`Cannot read ${tag}. Use a Git checkout and run "git fetch origin tag ${tag}".`, { cause })
    }
    entries = new Map()
    for (const entry of tree.split('\0')) {
      if (!entry) continue
      const tab = entry.indexOf('\t')
      const kind = entry.slice(0, tab).split(' ')[1]
      entries.set(entry.slice(tab + 1), kind)
    }
  }
  const kind = entries.get(path)
  if (kind !== 'blob' && kind !== 'tree') {
    throw new Error(`Missing file or directory at ${tag}: ${path}. Check the link against the released tree.`)
  }
  return kind
}
