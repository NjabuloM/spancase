<script setup>
import DefaultTheme from 'vitepress/theme'
const { Layout } = DefaultTheme
</script>

<template>
  <Layout>
    <template #home-hero-image>
      <figure class="sc-run" aria-label="Customer lookup with a revised prompt">
        <figcaption>
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="m4 6 6 6-6 6m9 0h7" />
          </svg>
          customer-lookup
          <span>6 events</span>
        </figcaption>
        <ol>
          <li>
            <span>Model request</span>
            <code>Find customer 42</code>
          </li>
          <li>
            <span>Tool call</span>
            <code>lookup_customer(<b>"42"</b>)</code>
          </li>
          <li>
            <span>Final answer</span>
            <code>Example Customer</code>
          </li>
        </ol>
        <div class="sc-summary">
          <ContractResult status="PASSED" />
          <DiffLabel>Prompt changed</DiffLabel>
        </div>
      </figure>
    </template>
  </Layout>
</template>
