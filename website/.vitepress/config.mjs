import { defineConfig } from 'vitepress'
import { release, repo, sidebar, tag } from './catalog.mjs'
import { configureMarkdown } from '../scripts/markdown.mjs'
import { watchSources } from '../scripts/stage.mjs'

const base = process.env.DOCS_BASE ?? '/spancase/'
if (!['/spancase/', '/'].includes(base)) {
  throw new Error('DOCS_BASE must be /spancase/ or /')
}

export default defineConfig({
  title: 'SpanCase',
  description: 'Test Java agents with LangChain4j and JUnit 5.',
  base,
  head: [['link', { rel: 'icon', type: 'image/svg+xml', href: `${base}mark.svg` }]],
  srcDir: '.staging',
  vite: { plugins: [{ name: 'spancase-sources', configureServer: watchSources }] },
  ignoreDeadLinks: false,
  markdown: {
    theme: { light: 'github-light-high-contrast', dark: 'github-dark' },
    config: configureMarkdown
  },
  themeConfig: {
    logo: '/mark.svg',
    sidebar,
    nav: [
      { text: 'Guide', link: '/guide/getting-started' },
      { text: 'Examples', link: '/examples/customer-lookup' },
      { text: tag, link: release },
      { text: 'GitHub', link: repo }
    ]
  }
})
