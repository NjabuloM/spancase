<script setup>
import DefaultTheme from 'vitepress/theme'
import LookupDemo from './LookupDemo.vue'
import { useData, withBase } from 'vitepress'
import { pages, release, repo, sidebar, sourceUrl, tag } from '../catalog.mjs'

const { Layout } = DefaultTheme
const { page } = useData()
</script>

<template>
  <Layout>
    <template #doc-before>
      <nav class="sc-meta" aria-label="Release and page source">
        <a :href="release">Stable {{ tag }}</a>
        <a :href="sourceUrl(pages.get(page.relativePath))">Page source</a>
      </nav>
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
      <LookupDemo />
    </template>
  </Layout>
</template>
