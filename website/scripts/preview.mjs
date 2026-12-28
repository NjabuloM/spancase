import assert from 'node:assert/strict'
import { preview } from 'vite'
import config from '../.vitepress/config.mjs'

const { base } = config
const server = await preview({
  configFile: false,
  appType: 'mpa',
  base,
  build: { outDir: '.vitepress/dist' },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true }
})

if (process.argv.includes('--check')) {
  try {
    const url = server.resolvedUrls.local[0]
    const read = async (path) => {
      const response = await fetch(new URL(path, url), { redirect: 'error' })
      assert.equal(response.status, 200, response.url)
      return response.text()
    }
    const home = await read('./')
    assert.ok(home.includes(`href="${base}guide/getting-started.html"`), 'Missing guide link')
    assert.ok(home.includes(`src="${base}mark.svg"`), 'Missing logo')
    assert.match(await read('guide/getting-started.html'), /TOO_MANY_CALLS/)
    assert.match(await read('mark.svg'), /<svg/)
    console.log(`Verified home, nested guide and logo at ${url}`)
  } finally {
    await server.close()
  }
} else {
  server.printUrls()
}
