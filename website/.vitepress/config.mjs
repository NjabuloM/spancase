import { defineConfig } from 'vitepress'

const base = process.env.DOCS_BASE ?? '/spancase/'
if (!['/spancase/', '/'].includes(base)) {
  throw new Error('DOCS_BASE must be /spancase/ or /')
}

export default defineConfig({
  title: 'SpanCase',
  description: 'Test Java agents with LangChain4j and JUnit 5.',
  base,
  srcDir: 'src',
  ignoreDeadLinks: false,
  themeConfig: {
    logo: '/mark.svg',
    nav: [
      { text: 'Get started', link: '/guide/getting-started' },
      { text: 'GitHub', link: 'https://github.com/NjabuloM/spancase' }
    ]
  }
})
