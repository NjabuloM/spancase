<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { withBase } from 'vitepress'
import { repo, tag } from '../catalog.mjs'

// Reviewed excerpts from CustomerScenario and CustomerWorkflowTest at the catalogue tag.
const testFile = `${repo}/blob/${tag}/examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java`
const original = 'Use lookup_customer once for customer ID 42. Give only the name.'
const revised = 'Find customer 42 with exactly one lookup_customer call. Return the name only.'
const scenarios = [
  {
    id: 'duplicate', label: 'Duplicate lookup', prompt: revised, lookups: ['42', '42'],
    answer: 'Example Customer', heading: 'Right answer. Wrong count.',
    result: 'Answer passed. The second lookup failed one-lookup.',
    // The guide edits reviewPromptChange to assert the answer. This test checks the finding.
    lines: 'L116-L130'
  },
  {
    id: 'correct', label: 'Correct lookup', prompt: original, lookups: ['42'],
    answer: 'Example Customer', heading: 'One lookup. Right answer.',
    result: 'Answer and all six contracts passed on replay.',
    lines: 'L65-L71'
  },
  {
    id: 'wrong', label: 'Incorrect ID', prompt: revised, lookups: ['43'],
    answer: 'Unknown customer', heading: 'Wrong customer. Approval rejected.',
    result: 'The correct-customer contract failed. Approval rejected. v1 remains selected.',
    lines: 'L89-L104'
  },
  {
    id: 'revised', label: 'Revised prompt', prompt: revised, lookups: ['42'],
    answer: 'Example Customer', heading: 'New wording. Same behaviour.',
    result: 'Answer and all six contracts passed. Two model requests changed.',
    lines: 'L81-L87'
  }
] as const

const ready = ref(false)
onMounted(() => { ready.value = true })
const selected = ref(0)
const run = computed(() => scenarios[selected.value])
const events = computed(() => {
  const { lookups, answer, prompt } = run.value
  const wording = prompt === original ? 'Original prompt' : 'Revised prompt'
  return [
    ['Model request', wording],
    ['Model response', lookups.length === 2 ? 'Requests two lookups' : 'Requests one lookup'],
    ...lookups.flatMap(id => [
      ['Tool call', `lookup_customer("${id}")`],
      ['Tool result', answer]
    ]),
    ['Model request', wording + (lookups.length === 2 ? ' + results' : ' + result')],
    ['Final answer', answer]
  ]
})
</script>

<template>
  <figure class="sc-run">
    <figcaption>
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="m4 6 6 6-6 6m9 0h7" />
      </svg>
      customer-lookup
      <span>Simulation · Synthetic data</span>
    </figcaption>
    <fieldset :disabled="!ready">
      <legend class="visually-hidden">Choose a customer lookup scenario</legend>
      <label v-for="(option, index) in scenarios" :key="option.id">
        <input v-model="selected" type="radio" name="lookup" :value="index">
        {{ option.label }}
      </label>
    </fieldset>
    <p class="visually-hidden" role="status" aria-atomic="true">{{ run.result }}</p>
    <h2>{{ run.heading }}</h2>
    <p class="sc-prompt">{{ run.prompt }}</p>
    <p class="sc-counts">{{ events.length }} events · 2 model calls · {{ run.lookups.length === 2 ? '2 tool calls' : '1 tool call' }}</p>
    <ol class="sc-timeline" start="0" aria-label="Events in sequence, starting at zero">
      <li v-for="([kind, value], index) in events" :key="index"
          :class="{ 'sc-excess': run.id === 'duplicate' && index === 4 }">
        <span>{{ kind }}</span>
        <code>{{ value }}</code>
      </li>
    </ol>
    <div class="sc-summary">
      <p v-if="run.id !== 'wrong'"><ContractResult status="PASSED" /> The answer matches the expected name.</p>
      <template v-if="run.id === 'duplicate'">
        <p><ContractResult status="FAILED" /> <span>The <code>one-lookup</code> contract saw two calls.</span></p>
        <code class="sc-rule">count("one-lookup", tool(LOOKUP), 1, 1)</code>
        <p class="sc-note">The minimum and maximum are both one. A single model response requested two lookups.
          The second call triggered <code>TOO_MANY_CALLS</code> at event 4, counting from zero.</p>
        <p class="sc-note">In the walkthrough, <code>reviewPromptChange()</code> checks the returned name.
          The linked regression test verifies that SpanCase catches the extra call.</p>
      </template>
      <template v-else-if="run.id === 'wrong'">
        <p><ContractResult status="FAILED" /> <span><code>correct-customer</code> expected 42 and saw 43.</span></p>
        <p class="sc-note"><code>ARGUMENT_SCHEMA_VIOLATION</code></p>
        <p class="sc-note"><strong>Approval rejected.</strong> The stub had already run when SpanCase
          checked the <code>wrong-id</code> candidate for approval. This check happens before replay.
          <code>v1</code> remains selected.</p>
      </template>
      <template v-else>
        <p><ContractResult status="PASSED" /> All six contracts passed.</p>
        <template v-if="run.id === 'revised'">
          <p><DiffLabel /> <span>2 × <code>MODEL_REQUEST_DRIFT</code></span></p>
          <p class="sc-note">Both model requests changed relative to <code>v1</code>.
            The rules allow different wording. Elapsed time may vary.
            Comparing runs leaves <code>v1</code> selected.</p>
        </template>
        <p v-else class="sc-note">Offline replay used the recorded model responses and tool result from <code>v1</code>.</p>
      </template>
    </div>
    <div class="sc-links">
      <a :href="withBase('/guide/getting-started.html')">Run this example</a>
      <a :href="`${testFile}#${run.lines}`">Read the Java test</a>
    </div>
  </figure>
</template>
