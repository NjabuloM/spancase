<script setup>
import DefaultTheme from 'vitepress/theme'
import { useData, withBase } from 'vitepress'
import { pages, release, repo, sidebar, sourceUrl, tag } from '../catalog.mjs'

const { Layout } = DefaultTheme
const { page } = useData()
</script>

<template>
  <Layout>
    <template #doc-before>
      <div class="sc-meta">
        <a :href="release">Stable {{ tag }}</a>
        <a :href="sourceUrl(pages.get(page.relativePath))">Page source</a>
      </div>
      <details class="sc-browse">
        <summary>Browse documentation</summary>
        <div v-for="group in sidebar" :key="group.text">
          <strong>{{ group.text }}</strong>
          <a v-for="item in group.items" :key="item.link" :href="withBase(item.link + '.html')">{{ item.text }}</a>
        </div>
      </details>
    </template>
    <template #home-hero-info-before>
      <p class="sc-eyebrow">Record. Replay. Verify.</p>
    </template>
    <template #home-hero-actions-after>
      <p class="sc-release">
        <a :href="release">Stable {{ tag }}</a>
        ·
        <a :href="`${repo}/blob/${tag}/LICENSE`">Apache-2.0 licence</a>
        ·
        <a :href="sourceUrl(pages.get('index.md'))">Page source</a>
      </p>
    </template>
    <template #home-hero-image>
      <figure class="sc-run">
        <figcaption>
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="m4 6 6 6-6 6m9 0h7" />
          </svg>
          customer-lookup
          <span>8 events · 3 shown</span>
        </figcaption>
        <h2>Right answer. <span>Wrong count.</span></h2>
        <ol>
          <li>
            <span>First call</span>
            <code>lookup_customer(<b>"42"</b>)</code>
          </li>
          <li>
            <span>Second call</span>
            <code>lookup_customer(<b>"42"</b>)</code>
          </li>
          <li>
            <span>Final answer</span>
            <code>Example Customer</code>
          </li>
        </ol>
        <div class="sc-summary">
          <p><ContractResult status="PASSED" /> The answer matches the expected name.</p>
          <p><ContractResult status="FAILED" /> <span>The <code>one-lookup</code> contract saw two calls.</span></p>
          <code class="sc-rule">count("one-lookup", tool(LOOKUP), 1, 1)</code>
          <p>The last two values set the minimum and maximum to one call. The second call triggers <code>TOO_MANY_CALLS</code>.</p>
        </div>
      </figure>
    </template>
  </Layout>
</template>
