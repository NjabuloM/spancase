# Match requests and report drift

Use one `RequestMatcher` per sequential execution. It identifies a recorded request, checks the incoming evidence and returns the recorded request sequence. A changed prompt can produce a warning while still selecting the same logical turn. Use [offline replay](deterministic-replay.md) to supply recorded responses and tool results.

## Compare a run

This example compares a [LangChain4j capture](langchain4j-capture.md) with the `lookup` fixture. Supply the fixture root as a `Path` and a [capture policy](recording-storage.md#configure-capture) that permits the evidence you need. Import `ExecutionEvent` from `dev.spancase.core.event` and `RecordingStore`, `RequestMatcher` and `Normalization` from `dev.spancase.core.recording`.

```java
var store = new RecordingStore(root, "lookup", policy);
var matcher = store.matcher("example");
for (var event : capture.events()) {
    if (event.kind() == ExecutionEvent.Kind.MODEL_REQUEST
            || event.kind() == ExecutionEvent.Kind.TOOL_CALL) {
        var match = matcher.match(event);
        match.warning().ifPresent(System.err::println);
    }
}
matcher.unconsumed().forEach(System.err::println);
```

Pass only opening events in observed order. The matcher resolves the scenario, previously matched parent, operation and occurrence. Separate runs can have different invocation IDs. A stable occurrence key allows reordering. Use zero-based positions only when count and order are invariant. An explicit jump over an earlier position fails, but renumbering after a skipped turn can hide which turn was lost. See [ADR-002](ADR/ADR-002-request-identity-and-replay-matching.md).

Grouped retries reuse their invocation ID and match once per attempt in increasing order from zero. A match, including one with a warning, advances that group. A rejected request throws `RequestMatcher.Failure` without advancing or trying another address. Inspect `code()` and `diagnostic()` for the reason. At the end, `unconsumed()` reports each skipped interaction once and each outstanding attempt in a started retry group.

## Model drift

| Policy | Complete equal requests | Different requests | Comparison unavailable |
|---|---|---|---|
| `WARN` (default) | `EQUAL` | `DIFFERENT` with warning | `UNAVAILABLE` with warning |
| `FAIL` | `EQUAL` | Throw `MODEL_REQUEST_DRIFT` | Throw `MODEL_REQUEST_DRIFT_UNAVAILABLE` |
| `IGNORE` | `SKIPPED` | `SKIPPED` | `SKIPPED` |

Warnings use the same codes as failures. Diagnostics include the logical invocation, available sequence references, payload availability and a reason. They exclude request values and fingerprints. All three policies enforce identity, retry order and tool checks.

### Fingerprint inputs

The `model-request-v2` canonicalisation encodes four components in order. They are the model input profile, provider, model name and complete request payload. Encode each with `EventJson.writePayload`, wrapping each metadata value as a scalar, including null. Join the four JSON fragments with commas inside square brackets without extra whitespace. The fingerprint is the lowercase hexadecimal SHA-256 digest of those UTF-8 bytes.

Object keys sort by Java string order at every level. Arrays retain order. Numbers use exact decimal values with trailing zeros removed, so `1.00` and `1` compare equally. Text retains case and whitespace. A captured null differs from an absent member. Event IDs, invocation IDs, timing, tracing and provenance are outside the tuple.

For LangChain4j, `effective-v1` describes the request passed to the standard `doChat` boundary after merging defaults and overrides. The payload includes the following supported fields when present.

- Ordered messages with roles, names, content, assistant tool calls and tool results. Call IDs in message history are ordinary payload fields. They never select an interaction.
- Tool names, descriptions, strictness, parameter schemas and tool choice.
- Model name, temperature, top P, top K, frequency and presence penalties, output limit and stop sequences.
- Response format, schema name and supported schema contents.

Arbitrary attributes and provider internals are outside this projection. Opaque chat overrides, provider-specific parameter classes and withheld content leave incomplete evidence. [SPAN-19](../BACKLOG.md#span-19--compare-provider-specific-effective-requests-in-langchain4j) tracks provider coverage. A missing input profile denotes the generic payload as supplied. A legacy request without a profile and a new effective request have different coverage, so their comparison is unavailable.

### Privacy and older recordings

If a rule withholds the provider, model name or input profile on either side, the matcher treats the comparison as unavailable. This applies even when the payload is complete and the other request simply lacks that label. The matcher discards the affected fingerprint. Restricted identity labels such as scenario, operation and occurrence key still raise `CAPTURE_POLICY_ERROR` under every drift policy.

The store applies current read restrictions to both sides before comparison. Omitted, redacted or partial inputs cannot establish equality, even if a cached fingerprint exists. The manifest identifies the stored rules as `model-request-v2`, normalisation profile `identity`, version `1`. Missing or different identifiers, including the old `payload-v1` profile, prevent reuse. With complete permitted evidence and the same input coverage, the matcher recomputes both fingerprints under current rules. Otherwise it applies the unavailable policy. See [ADR-007](ADR/ADR-007-privacy-and-redaction.md#matching-compatibility).

## Tool checks and explicit normalisation

Tool calls require the same logical address, exact tool name and equal canonical arguments. Arguments use the same payload encoding as model requests. Missing or incomplete argument evidence fails with `RECORDING_PAYLOAD_UNAVAILABLE` before normalisation. A different name or material argument change fails with `REPLAY_TOOL_MISMATCH`.

The default is `Normalization.NONE`. For example, a test can require strict model comparison while ignoring a generated call ID in two history messages and a volatile field in one tool's arguments.

```java
var rules = new Normalization(
        Set.of("/messages/1/toolCalls/0/callId", "/messages/2/callId"),
        Map.of("lookup_customer", Set.of("/stamp")));
var strict = store.matcher("example", RequestMatcher.DriftPolicy.FAIL, rules);
```

Use `java.util.Set` and `java.util.Map`. Paths start at the payload root and use exact, case-sensitive field names and zero-based array indices. Wildcards are unsupported. A matching scalar becomes a captured null for comparison only. Missing fields stay missing and containers remain intact. Tool rules apply only to the named tool. Model rules force recomputation on both sides. Rules and transformed values are never written to the recording.

See [RequestMatcherTest](../spancase-core/src/test/java/dev/spancase/core/recording/RequestMatcherTest.java) for divergence cases and [ReferenceAgentTest](../spancase-langchain4j/src/test/java/dev/spancase/langchain4j/ReferenceAgentTest.java) for a complete fixture comparison.

### Investigate REPLAY_TOOL_MISMATCH

At the reported operation, compare the requested tool name and arguments with the recording. If the recording looked up customer 42 and the current call asks for 43, replay stops with `REPLAY_TOOL_MISMATCH`. Returning the recorded name would answer a different question. Check the ID your application supplied before changing the baseline. Keep customer IDs in the comparison even when you ignore volatile fields such as timestamps.
