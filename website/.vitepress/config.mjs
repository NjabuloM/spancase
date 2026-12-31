import { defineConfig } from 'vitepress'
import { release, repo, sidebar, tag } from './catalog.mjs'
import { discovery } from './discovery.mjs'
import { configureMarkdown } from '../scripts/markdown.mjs'
import { watchSources } from '../scripts/stage.mjs'
import { searchAccessibility } from './search-accessibility.mjs'

export default defineConfig({
  ...discovery,
  title: 'SpanCase',
  description: 'Test Java agents with LangChain4j and JUnit 5.',
  srcDir: '.staging',
  vite: { plugins: [searchAccessibility, { name: 'spancase-sources', configureServer: watchSources }] },
  ignoreDeadLinks: false,
  markdown: {
    theme: { light: 'github-light-high-contrast', dark: 'github-dark' },
    config: configureMarkdown
  },
  themeConfig: {
    search: {
      provider: 'local',
      options: { disableDetailedView: true, disableQueryPersistence: true }
    },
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
