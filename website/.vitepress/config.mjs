import { defineConfig } from 'vitepress'

const base = process.env.DOCS_BASE ?? '/spancase/'
if (!['/spancase/', '/'].includes(base)) {
  throw new Error('DOCS_BASE must be /spancase/ or /')
}

export default defineConfig({
  title: 'SpanCase',
  description: 'Test Java agents with LangChain4j and JUnit 5.',
  base,
  head: [['link', { rel: 'icon', type: 'image/svg+xml', href: `${base}mark.svg` }]],
  srcDir: 'src',
  ignoreDeadLinks: false,
  markdown: {
    theme: { light: 'github-light-high-contrast', dark: 'github-dark' }
  },
  themeConfig: {
    logo: '/mark.svg',
    nav: [
      { text: 'Guide', link: '/guide/getting-started' },
      { text: 'v0.1.0', link: 'https://github.com/NjabuloM/spancase/releases/tag/v0.1.0' },
      { text: 'GitHub', link: 'https://github.com/NjabuloM/spancase' }
    ]
  }
})
