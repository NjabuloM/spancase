# ADR-001: Execution event model and recording format

**Status:** Accepted

**Date:** 2026-12-21

## Context

Adapters need a common representation for model and tool interactions. A recorded failure can be useful evidence, and a replayed success can still violate a contract. A fixture must also distinguish captured JSON nulls from unavailable values at any depth.

## Decision

### One observation per event

[ExecutionEvent](../../spancase-core/src/main/java/dev/spancase/core/event/ExecutionEvent.java) is immutable. Each event has a stable `scenarioId`, a concrete `executionId`, an `eventId` unique within that execution and a non-negative `sequence` describing observed order. Assign these once and preserve them through serialisation.

Use [ADR-002](ADR-002-request-identity-and-replay-matching.md) to assign `invocationId` and the logical address. The address includes the scenario, optional `parentInvocationId` (absent at the scenario root), stable `operation` and at most one of `occurrenceKey` or zero-based `position`. Only use a position when the caller declares positional matching. A tool retains its parent model invocation ID even after the model has returned.

The opening observation and its outcome share an invocation ID and zero-based `attempt`. Explicitly grouped retries increment the attempt and reuse the logical ID. Give every observation its own event ID. Provider IDs and sequence numbers have no role in selection.

| Kind | Outcome | Payload |
|---|---|---|
| `MODEL_REQUEST` | `STARTED` | Request and permitted message history |
| `MODEL_RESPONSE` | `SUCCEEDED` | Response, including permitted tool requests |
| `MODEL_ERROR` | `FAILED` | Structured failure |
| `TOOL_CALL` | `STARTED` | Arguments |
| `TOOL_RESULT` | `SUCCEEDED` | Result |
| `TOOL_ERROR` | `FAILED` | Structured failure |
| `FINAL_OUTPUT` | `SUCCEEDED` | Application output |

Model events may include `provider` and `model`. Schema `1.1.0` adds an optional `inputProfile` label for the settings visible to the adapter, such as LangChain4j's `effective-v1`. Its absence describes the payload as supplied. The manifest separately identifies the rules for [comparing those inputs](../request-matching.md).

When privacy rules suppress any of these optional labels, omit the restricted value and set `modelMetadataWithheld` to `true`. This optional boolean defaults to `false`. It prevents comparison even if the request payload itself remains complete. Once recorded, it survives a later read under looser rules.

Every tool call, result and error requires both `toolName` and `parentInvocationId`. The event constructor checks that the parent ID is present. The recording layer checks that the ID refers to the correct model invocation in the execution.

The `timestamp` is a UTC instant. Optional `duration` is non-negative. A `traceId` may carry a `spanId` for correlation without an OpenTelemetry dependency.

Each event has one `provenance` of `LIVE`, `RECORDED` or `STUBBED`. The kind determines the execution outcome. The reader checks the supplied outcome against the kind. Contract results belong to a separate evaluation and never follow from either field.

### Payloads

Use safe labels for identifiers and apply [ADR-007](ADR-007-privacy-and-redaction.md) before constructing a payload. The codec serialises the supplied data. It cannot decide which values are safe. Default to `{"omitted":"capture-disabled"}` when a category is disabled.

Within a [recording bundle](../recording-storage.md), a complete payload may instead be stored as a top-level reference such as `{"reference":"payloads/2.json"}`. The recording reader verifies the manifest reference and digest before restoring the payload. Standalone events require inline data.

Every inline payload node has exactly one of these forms.

| Form | Example | Availability |
|---|---|---|
| Scalar | `{"value":null}` | `CAPTURED` for null, boolean, string or decimal |
| Omission | `{"omitted":"capture-disabled"}` | `OMITTED` with a safe reason |
| Redaction | `{"redacted":"contact-data"}` | `REDACTED` with a safe rule ID |
| Object | `{"fields":{"country":{"value":"ZA"}},"withheld":["unsafe-key"]}` | Derived from children and optional withheld rule IDs |
| Array | `{"items":[{"redacted":"contact-data"},{"value":null}]}` | Derived from children in their original positions |

The wrapper keeps user field names separate from control fields. A withheld map entry contributes only its rule ID to the containing object's set. Discard the key and value. Any unavailable child or withheld entry makes the container `PARTIAL` all the way to the root. Empty containers with no withheld entries are complete. Readers can still inspect complete siblings. An independent `availability` flag is invalid.

### Canonical JSON and versions

[EventJson](../../spancase-core/src/main/java/dev/spancase/core/event/EventJson.java) writes one compact object. For example, the following tool call has one captured argument.

```json
{"attempt":0,"eventId":"e3","executionId":"run","invocationId":"t","kind":"TOOL_CALL","operation":"find","outcome":"STARTED","parentInvocationId":"m","payload":{"fields":{"country":{"value":"ZA"}}},"provenance":"LIVE","scenarioId":"demo","sequence":3,"timestamp":"1970-01-01T00:00:00Z","toolName":"lookup"}
```

- Sort object keys at every depth and unique withheld rule IDs by Java string order (UTF-16 code units). Preserve array order and Unicode content. Use Jackson's compact string escaping.
- Emit exact decimal payload numbers using `BigDecimal.stripTrailingZeros().toString()`. Sequence, position and attempt are integers. Use `Instant.toString()` and `Duration.toString()` for time values. Omit absent optional metadata.
- The manifest owns `schemaVersion` and `requiredFeatures`. Version `1.0.0` defines no required extensions. Accept valid `1.MINOR.PATCH` versions with no required features and ignore unknown optional fields. Reject other majors and unknown required features with `RECORDING_SCHEMA_UNSUPPORTED`.
- Reject malformed versions, duplicate keys, per-event version or feature overrides, missing required data, conflicting payload forms and unknown enum values with `RECORDING_INVALID`. Keep parser details and fixture data out of diagnostics.

### Codec limits

The version 1 writer and reader apply the same inclusive limits to metadata and payloads. Every event the writer returns must round-trip through the reader under the same configuration.

| JSON component | Maximum | Counting rule |
|---|---:|---|
| Number | 1,000 | Characters in the complete token, including sign, decimal point and exponent |
| Absolute decimal scale | 2,147,483,647 | Magnitude of the `BigDecimal` scale after stripping trailing zeroes |
| Property name | 50,000 | UTF-16 code units after JSON unescaping |
| String value | 1,000,000 | UTF-16 code units after JSON unescaping |
| Nesting depth | 128 | Open objects and arrays, counting the event object as depth 1 and including payload wrappers |

The reader checks numeric token length before normalisation. The writer checks the canonical form. Both exclude the normalised scale `Integer.MIN_VALUE` because the parser can reject such values depending on the number of significant digits, even within the token limit.

Both reject unsupported sizes and scales with `RECORDING_INVALID: event exceeds JSON codec limits` and suppress the offending key or value. The writer bounds recursion while building the tree so deeply nested payloads fail before serialisation.

### LangChain4j tool failure timing

AI Services can recover from an executor exception by consulting the model again. An exception raised when reading a lazy result can instead end the run. The exception type and event order alone cannot distinguish these paths.

For a thrown `TOOL_ERROR`, the adapter records `failureType` and `failureStage` when permitted. The stage is `EXECUTION` if the executor threw or `RESULT_READ` if reading its result threw. A returned error flag produces `ToolReportedError` with withheld content. That content would be needed to construct the next tool message.

These fields belong to the adapter's structured payload. The event schema and request fingerprints stay unchanged. Older recordings remain readable. LangChain4j replay rejects reported errors and thrown tool failures with missing or unknown timing before substituting any response. Inferring timing from adjacent events could silently change the application's retry behaviour.

## Alternatives considered

- **Framework-specific events.** Storing provider request objects would tie readers to an adapter and its library versions. The core model lets adapters share recordings.
- **One event per completed interaction.** Combining the request and outcome would lose the order in which overlapping operations began and leave no observation for an interrupted call.
- **Stored container availability.** A parent marked complete could contradict a withheld child after redaction. Deriving availability keeps the two consistent.
- **Generic JSON trees in the public API.** A JSON null alone cannot distinguish an observed null from a withheld value. Typed payloads preserve this distinction and keep Jackson internal.
- **Independent versions on each event.** A second version could disagree with the manifest. A single manifest version lets a reader check support for the entire bundle before interpreting events.

## Consequences

The codec reads a single event under the supplied manifest version. It never rewrites a fixture or preserves unknown optional fields for migration.

[ADR-004](ADR-004-recording-and-baseline-lifecycle.md) governs UTF-8 and LF framing, stream integrity, external payloads and publication. The recording layer validates relationships across events and supplies safe recording context for errors. Request matching and fingerprint normalisation remain separate from event serialisation.

## Validation evidence

[EventJsonTest](../../spancase-core/src/test/java/dev/spancase/core/event/EventJsonTest.java) pins canonical JSON, exercises retries and partial payloads, and checks schema compatibility. It verifies that all three tool event kinds require a parent during construction and decoding.

[EventJsonLimitsTest](../../spancase-core/src/test/java/dev/spancase/core/event/EventJsonLimitsTest.java) checks round-trip equality and canonical stability at the limits, rejection beyond them and safe handling of a payload nested 10,000 levels deep. A 487-digit significand round-trips at scale `Integer.MIN_VALUE + 1` and is rejected at `Integer.MIN_VALUE`.
