import { realpathSync, statSync } from 'node:fs'
import { posix, resolve } from 'node:path'
import { pages, repo, sourceUrl, tag } from '../.vitepress/catalog.mjs'
import { root } from './stage.mjs'

const routes = new Map([...pages].map(([page, file]) => [file, page]))

// Resolve from the authoring file, before VitePress adds the deployment base.
export function destination(source, href) {
  if (!href || /^(?:[a-z][a-z\d+.-]*:|[/?#])/i.test(href)) return href
  const [, path, suffix] = href.match(/^([^?#]+)(.*)$/)
  const target = posix.join(posix.dirname(source), decodeURIComponent(path))
  if (target === '..' || target.startsWith('../') || target.includes('\\')) throw new Error(`Link outside repository: ${href}`)
  const page = routes.get(target)
  if (page) return `/${page}${suffix}`
  if (target === 'docs/releasing.md') return sourceUrl(target) + suffix

  const file = resolve(root, target)
  if (realpathSync(file) !== file) throw new Error(`Unexpected link target: ${target}`)
  const kind = statSync(file).isDirectory() ? 'tree' : 'blob'
  return `${repo}/${kind}/${tag}/${encodeURI(target)}${suffix}`
}

// The architecture chart uses labelled nodes and directed edges. Keep the same
// paths in an HTML diagram that wraps on narrow screens and needs no scripts.
function architectureChart(content, escape) {
  const [header, ...edges] = content.trim().split(/\r?\n/)
  if (header !== 'flowchart TD') throw new Error('Unsupported Mermaid diagram')
  const labels = new Map()
  const paths = new Map()
  for (const edge of edges) {
    const match = edge.trim().match(/^(\w+)(?:\["([^"]+)"\])? -->\s*(?:\|([^|]+)\|\s*)?(\w+)(?:\["([^"]+)"\])?$/)
    if (!match) throw new Error(`Unsupported architecture edge: ${edge}`)
    const [, from, start, action, to, end] = match
    if (start) labels.set(from, start)
    if (end) labels.set(to, end)
    if (!paths.has(from)) paths.set(from, [])
    paths.get(from).push({ action, to })
  }
  const label = id => {
    if (!labels.has(id)) throw new Error(`Missing architecture label: ${id}`)
    return escape(labels.get(id))
  }
  const rows = [...paths].map(([from, targets]) => {
    const items = targets.map(({ action, to }) =>
      `<li>${action ? `<small>${escape(action)}</small> ` : ''}${label(to)}</li>`)
    return `<div><dt>${label(from)}</dt><dd><ul>${items.join('')}</ul></dd></div>`
  })
  return `<figure class="sc-flow"><figcaption>Follow the arrows from each component to its destinations.
    The adapter captures events for checks and comparison. Explicit approval selects a recording for replay.</figcaption>
    <dl>${rows.join('')}</dl></figure>\n`
}

export function configureMarkdown(md) {
  const { link_open: link, fence } = md.renderer.rules
  md.renderer.rules.link_open = (tokens, index, options, env, renderer) => {
    const source = pages.get(env.relativePath)
    const token = tokens[index]
    if (source) token.attrSet('href', destination(source, token.attrGet('href')))
    return link(tokens, index, options, env, renderer)
  }
  md.renderer.rules.fence = (tokens, index, options, env, renderer) => {
    const token = tokens[index]
    if (token.info.trim() === 'mermaid' && pages.get(env.relativePath) === 'docs/architecture.md') {
      return architectureChart(token.content, md.utils.escapeHtml)
    }
    return fence(tokens, index, options, env, renderer)
  }
}
