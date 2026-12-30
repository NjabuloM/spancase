<script setup>
import DefaultTheme from 'vitepress/theme'
const { Layout } = DefaultTheme
</script>

<template>
  <Layout>
    <template #home-hero-info-before>
      <p class="sc-eyebrow">Record. Replay. Verify.</p>
    </template>
    <template #home-hero-actions-after>
      <p class="sc-release">
        <a href="https://github.com/NjabuloM/spancase/releases/tag/v0.1.0">Stable v0.1.0</a>
        ·
        <a href="https://github.com/NjabuloM/spancase/blob/v0.1.0/LICENSE">Apache-2.0 licence</a>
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
