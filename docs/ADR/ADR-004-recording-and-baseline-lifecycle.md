# ADR-004: Recording Lifecycle and Baseline Promotion

**Status:** Accepted  
**Date:** 2026-12-19  
**Decision owners:** SpanCase maintainers

## Context

Recordings are source-controlled fixtures used for replay and behavioral comparison. A process interruption, missing payload, incompatible schema, or implicit promotion must not leave a partial or unreviewed recording selected as the approved baseline. A recording may also contain a captured agent failure that is itself useful test behavior; execution outcome must therefore remain distinct from recording integrity and verification status.

The format uses a manifest, JSONL event stream, and optional external payloads. Atomic writes and explicit promotion must work for the complete recording bundle, not just one file.

## Decision

### Recording bundle and manifest

Each recording is an immutable directory bundle:

```text
<scenario>/
    scenario.json
    baseline.json
    recordings/
        <recording-id>/
            manifest.json
            events.jsonl
            payloads/              # optional
```

`scenario.json` contains stable scenario configuration. `manifest.json` identifies one concrete execution recording and contains:

- Format identifier and schema version.
- Scenario ID, recording ID and execution ID.
- Producer name/version and recording creation metadata.
- Event stream path and event count or integrity digest.
- Required format features and capture-completeness metadata.
- Payload references and integrity digests where external payloads are used.
- Execution outcome, kept distinct from recording integrity and contract verification.

Payload references must be relative to the recording bundle, remain inside it after path resolution, and include a digest so missing or changed content is detected. Credentials and authentication headers are never payloads. Payload policy/redaction metadata is visible in the manifest without making a redacted field appear replayable.

### Schema compatibility

The format schema uses `MAJOR.MINOR.PATCH`:

- A patch release changes documentation or fixes serialization without changing the accepted data shape or meaning.
- A minor release adds optional fields or optional features. Readers ignore unknown optional fields but must reject unknown entries in `requiredFeatures`.
- A major release changes required structure or semantics. A reader rejects a different major version.
- Within the same major, a reader may load an older minor using documented defaults. It may also load a newer minor when unknown fields are optional and every `requiredFeatures` entry is supported. It must not silently reinterpret values.
- Unsupported, corrupt or ambiguous formats fail with the scenario, recording ID, detected version and an actionable reason. Any future migration must be explicit and produce a new candidate; reading never mutates the source recording.

The manifest version governs the bundle. Events carry their own event-schema version only when a future format explicitly allows event-level evolution; the initial format requires event records to use the manifest's major version.

### Candidate creation and validation

A `record` operation writes to a unique temporary sibling directory, never directly to the selected baseline. The writer:

1. Creates the temporary bundle and records events/payloads.
2. Writes and closes the event stream and payloads, then verifies paths, counts, digests, required fields and schema support.
3. Writes the manifest last as the seal for a complete bundle.
4. Promotes the temporary directory to `recordings/<recording-id>` with an atomic same-filesystem move. If atomic move is unavailable, fail explicitly; do not silently fall back to a partially visible multi-file write.

Capture state is separate from execution outcome:

| Capture state | Meaning |
|---|---|
| `WRITING` | Temporary bundle is being written and is not readable as a candidate. |
| `VALID` | Bundle is sealed, structurally valid and all referenced bytes/digests are present. |
| `INCOMPLETE` | Capture ended before sealing or required data is missing. |
| `INVALID` | Structure, version, path, or integrity checks failed. |

An interrupted temporary bundle is ignored by normal discovery and may be removed by explicit cleanup. A fully captured execution whose agent outcome is failure can still be a `VALID` recording; promotion eligibility depends on scenario verification, not on whether the agent returned successfully.

### Replayability and redacted/incomplete data

Structural validity does not guarantee replayability. The reader checks required payloads before replay begins:

- A payload marked `CAPTURED` must resolve within the bundle and pass its digest check.
- A payload marked `REDACTED` or `OMITTED` is unavailable. If the selected replay path requires it, fail before invoking any model/tool and identify the payload reference and reason.
- A recording can be used for comparison only for categories supported by its captured data. A missing/redacted semantic value cannot be treated as equal; comparison reports it as unavailable or fails when that value is required for matching.
- No mode may silently fetch, regenerate, or live-execute missing payloads.

### Baseline promotion

`record` creates a candidate only. `update` is an explicit developer action that selects a sealed candidate as the approved baseline. Promotion requires:

- Candidate capture state is `VALID` and its schema is supported by the current reader.
- The manifest, event stream, and all referenced payloads pass integrity checks.
- All configured contracts passed; if no contracts were configured, the explicit promotion action remains the approval.
- The candidate has not already been mutated; recordings are immutable after sealing.

An agent execution failure is not by itself an integrity failure. A failed execution can be promoted only when its configured contracts pass (for example, a scenario intentionally expects a tool failure); otherwise promotion is rejected with the failing verification details.

`baseline.json` is a small pointer containing the approved recording ID and schema version. Promotion writes a temporary pointer beside it, validates the target bundle, then atomically replaces the pointer. This keeps the prior baseline selected until promotion completes and supports a source-control review of both the new immutable recording and pointer change. Promotion never rewrites the candidate and never occurs implicitly during `record`, `replay`, `verify` or `diff`.

Missing or incompatible baseline pointers, recordings or payloads fail with actionable diagnostics. Automatic record-if-missing is not supported.

### Deterministic lifecycle diagnostics

| Code | Condition |
|---|---|
| `RECORDING_INCOMPLETE` | Candidate was not sealed or required capture data is missing. |
| `RECORDING_INVALID` | Structure, path, digest or schema validation failed. |
| `RECORDING_SCHEMA_UNSUPPORTED` | Reader does not support the manifest major version or a required feature. |
| `RECORDING_PAYLOAD_UNAVAILABLE` | A required payload was omitted, redacted or is missing. |
| `BASELINE_MISSING` | No approved baseline pointer/target exists. |
| `BASELINE_CANDIDATE_INELIGIBLE` | Candidate fails integrity, compatibility or configured verification requirements. |

Diagnostics identify scenario/recording and relevant event or payload reference, and avoid printing sensitive content.

## Consequences

### Positive consequences

- A crash cannot publish a partial directory as a valid candidate or replace the selected baseline.
- Baseline promotion is one explicit, reviewable pointer change after candidate validation.
- Schema readers fail closed on incompatible semantics and do not mutate fixtures during load.
- Captured agent failures can be represented without conflating execution outcome with recording validity or test verification.
- Replay fails before side effects when required payloads are unavailable.

### Negative consequences

- Each recording uses a directory bundle and pointer file rather than a single flat JSONL baseline.
- Atomic directory moves and pointer replacement require staging on the same filesystem; unsupported filesystems produce an explicit error.
- Source-control promotion may add a recording bundle as well as update the pointer.
- Comparison capabilities are limited when payloads were omitted or redacted.

## Alternatives considered

### Write directly to the baseline file

Rejected. A process interruption could expose a partial recording or destroy the previous known-good baseline.

### Write candidate beside baseline and replace every file during promotion

Rejected. A recording with external payloads is multi-file, and a sequence of per-file replacements does not atomically select the complete bundle.

### Replace a directory named `baseline` atomically

Rejected. Replacing non-empty directories atomically is not consistently supported across target filesystems, especially Windows. An immutable recording directory plus a small replaceable pointer provides a narrower atomic operation.

### Treat every captured execution failure as an invalid recording

Rejected. The failure may be the expected behavior under test. Recording integrity, execution outcome and contract verification are separate facts.

## Validation evidence

This is a design decision for the recording/storage implementation stories. The SPAN-2 feasibility spike validates only in-memory interaction capture/substitution; it does not validate multi-file persistence or atomic moves. Those behaviors require implementation-level validation in SPAN-8 and baseline workflow validation in SPAN-13.
