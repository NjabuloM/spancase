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
- Event stream path, event count, and mandatory SHA-256 digest of the event stream.
- Required format features, capture completeness, and the policy version, enabled categories and safe rule identifiers defined by [ADR-007](ADR-007-privacy-and-redaction.md).
- For stored request fingerprints, a `matching` object with `canonicalisationVersion`, `normalisationProfile` and `normalisationVersion`. Follow [ADR-007](ADR-007-privacy-and-redaction.md#matching-compatibility) when reading fingerprints with missing or different identifiers.
- Payload references and integrity digests where external payloads are used.
- Execution outcome, kept distinct from recording integrity and contract verification.

### Event and payload bytes

Write `events.jsonl` as UTF-8 without a byte order mark (BOM). Each event occupies one line and ends with exactly one LF byte (`0x0A`), including the last event. An empty stream contains zero bytes. Reject invalid UTF-8, a BOM, raw carriage returns, blank lines or a missing final LF with `RECORDING_INVALID`.

After closing the stream, store the lowercase hexadecimal SHA-256 of its exact bytes in `eventsSha256`, including every LF. Store the number of events in `eventCount`. Readers verify both fields and hash the file as stored, without newline conversion or JSON reserialization. The digest detects changes relative to the manifest. Anyone able to rewrite both files could also replace the digest.

External payloads live under `payloads/`. References must be relative to the bundle, resolve within its `payloads/` directory and include a SHA-256 digest of the exact stored payload bytes. Preserve the original line endings of captured text payloads. Credentials and authentication headers are never payloads. Payload policy/redaction metadata is visible in the manifest without making a redacted field appear replayable.

Repositories that commit fixtures need equivalent [Git attributes](../../.gitattributes) for their configured paths. The JSONL rule keeps checkout line endings at LF. The later payload rule disables text conversion even for a payload named `*.jsonl`. The writer enforces encoding and record delimiters independently of Git.

### Schema compatibility

The format schema uses `MAJOR.MINOR.PATCH`:

- A patch release changes documentation or fixes serialization without changing the accepted data shape or meaning.
- A minor release adds optional fields or optional features. Readers ignore unknown optional fields but must reject unknown entries in `requiredFeatures`.
- A major release changes required structure or semantics. A reader rejects a different major version.
- Within the same major, a reader may load an older minor using documented defaults. It may also load a newer minor when unknown fields are optional and every `requiredFeatures` entry is supported. It must not silently reinterpret values.
- Unsupported, corrupt or ambiguous formats fail with the scenario, recording ID, detected version and an actionable reason. Any future migration must be explicit and produce a new candidate; reading never mutates the source recording.

The manifest version governs the bundle. Events carry their own event-schema version only when a future format explicitly allows event-level evolution; the initial format requires event records to use the manifest's major version.

### Candidate creation and validation

1. Generate a unique recording ID and stage the bundle in a unique temporary sibling of `recordings/<recording-id>`.
2. Close the stream and payloads, compute their digests, then write the manifest last. Validate the sealed bundle, including paths, counts, digests, required fields and schema support.
3. Acquire the scenario publication lock described below. While holding it, check the destination without following symbolic links. Any existing entry, including a dangling link, causes `RECORDING_ID_COLLISION`. Abort if absence cannot be established.
4. Still holding the lock, publish the entire directory in a single atomic move on the same filesystem. If unavailable, fail with `RECORDING_ATOMIC_MOVE_UNSUPPORTED`. Never copy files into place or remove an existing destination.

### Publication lock

All SpanCase writers, including `record` and `update`, must follow the same protocol for a scenario. Staging can proceed concurrently. Only the final publication steps need the lock.

1. Serialize threads in the JVM with a mutex keyed by the real path of the scenario's `recordings/` directory.
2. Under that mutex, acquire an exclusive `FileChannel` lock on `recordings/.spancase-publish.lock`. All processes use the same stable file. Keep it out of bundle discovery and source control. Never delete or replace it on release, since another process may already have it open.
3. Hold both locks from before inspecting the destination until the atomic move succeeds or fails. Release the file lock, close its channel and release the mutex on every exit path.

If reliable exclusive locking is unavailable or acquisition fails, abort with `PUBLICATION_LOCK_UNAVAILABLE` before touching the destination. The collision guarantee covers cooperating writers. An external process that ignores the lock can still race publication.

### Capture state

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

- A value marked `CAPTURED` is present inline or by reference. An external reference must resolve under the bundle's `payloads/` directory and pass its digest check.
- A field or payload marked `REDACTED` or `OMITTED` is unavailable. If the selected replay path requires it, fail before invoking any model or tool and identify the safe reference and reason. A missing model request used only for drift checks follows the [ADR-007 drift policy](ADR-007-privacy-and-redaction.md#behaviour-when-evidence-is-unavailable).
- Derive `PARTIAL` for retained containers with withheld descendants. Compare available fields and report gaps separately. Reject incomplete tool arguments and any reconstruction that needs a withheld field.
- No mode may silently fetch, regenerate, or live-execute missing payloads.

### Baseline promotion

`record` creates a candidate only. `update` is an explicit developer action that selects a sealed candidate as the approved baseline. Promotion requires:

- Candidate capture state is `VALID` and its schema is supported by the current reader.
- The manifest, event stream, and all referenced payloads pass integrity checks.
- Re-evaluate every configured contract against the candidate's immutable event stream during `update`. Do not rely on verification status captured during `record` or an earlier `verify` run. Every configured contract must return `PASSED`; any `NOT_EVALUATED`, `SKIPPED` or `FAILED` result blocks promotion and is reported. If a contract needs data unavailable in the recording, its result is `NOT_EVALUATED` and promotion is blocked.
- If no contracts are configured, the explicit `update` action remains the approval.
- The candidate has not already been mutated; recordings are immutable after sealing.

An agent execution failure is not by itself an integrity failure. A failed execution can be promoted only when its configured contracts pass (for example, a scenario intentionally expects a tool failure); otherwise promotion is rejected with the failing verification details. The `baseline.json` pointer records the recording ID and schema version plus the contract-set fingerprint and fresh `PASSED` results used for this promotion. These results remain verification evidence, separate from event provenance and execution outcome. The fingerprint is SHA-256 over the canonical, sorted list of stable contract IDs, their declared configuration, and the evaluator version; results are keyed by contract ID.

After validation and contract evaluation, write and close a unique temporary pointer beside `baseline.json`. Under the scenario publication lock, atomically install the first pointer or atomically replace the existing pointer. Require provider support for the operation on that filesystem. If support is unavailable or uncertain, fail with `BASELINE_ATOMIC_MOVE_UNSUPPORTED` and leave the prior selection unchanged. Never delete the old pointer first or fall back to copying. Promotion never rewrites the candidate and never occurs implicitly during `record`, `replay`, `verify` or `diff`.

Missing or incompatible baseline pointers, recordings or payloads fail with actionable diagnostics. Automatic record-if-missing is not supported.

### Deterministic lifecycle diagnostics

| Code | Condition |
|---|---|
| `RECORDING_INCOMPLETE` | Candidate was not sealed or required capture data is missing. |
| `RECORDING_INVALID` | Structure, path, digest or schema validation failed. |
| `RECORDING_ID_COLLISION` | A candidate destination already exists; the sealed recording was not replaced. |
| `PUBLICATION_LOCK_UNAVAILABLE` | The writer cannot obtain reliable exclusive access for publication. |
| `RECORDING_ATOMIC_MOVE_UNSUPPORTED` | The filesystem cannot publish the candidate directory atomically. |
| `BASELINE_ATOMIC_MOVE_UNSUPPORTED` | The provider cannot guarantee atomic installation or replacement of the baseline pointer. |
| `RECORDING_SCHEMA_UNSUPPORTED` | Reader does not support the manifest major version or a required feature. |
| `RECORDING_PAYLOAD_UNAVAILABLE` | A required payload was omitted, redacted or is missing. |
| `BASELINE_MISSING` | No approved baseline pointer/target exists. |
| `BASELINE_CANDIDATE_INELIGIBLE` | Candidate fails integrity, compatibility or configured verification requirements. |
| `BASELINE_CONTRACTS_UNVERIFIED` | A configured contract returned `NOT_EVALUATED` or `SKIPPED` during promotion re-evaluation. |

Diagnostics identify scenario/recording and relevant event or payload reference, and avoid printing sensitive content.

## Consequences

### Positive consequences

- Readers see only complete published bundles. During promotion they see either the previous pointer or the complete new pointer.
- Concurrent SpanCase writers cannot overwrite a sealed recording on an ID collision.
- The mandatory event digest detects changes to persisted event bytes even when event count is unchanged.
- Baseline promotion is one explicit, reviewable pointer change after candidate validation.
- Schema readers fail closed on incompatible semantics and do not mutate fixtures during load.
- Captured agent failures can be represented without conflating execution outcome with recording validity or test verification.
- Replay fails before side effects when required payloads are unavailable.

### Negative consequences

- Each recording uses a directory bundle and pointer file rather than a single flat JSONL baseline.
- Atomic directory moves and pointer replacement require staging on the same filesystem; unsupported filesystems produce an explicit error.
- Source-control promotion may add a recording bundle as well as update the pointer.
- Comparison capabilities are limited when payloads were omitted or redacted.
- Contract re-evaluation during promotion requires configured contract definitions and an evaluator to be available, with all required contract inputs present in the candidate event stream.

## Alternatives considered

### Check for existence and then move without locking

Rejected. Another writer could create the target between those calls. [Java 21's Files.move](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/Files.html#move(java.nio.file.Path,java.nio.file.Path,java.nio.file.CopyOption...)) ignores other move options with `ATOMIC_MOVE` and lets the provider decide what happens to an existing target. A native atomic move that refuses existing targets could also protect against uncoordinated writers, but would require platform-specific support.

### Write directly to the baseline file

Rejected. A process interruption could expose a partial recording or destroy the previous known-good baseline.

### Write candidate beside baseline and replace every file during promotion

Rejected. A recording with external payloads is multi-file, and a sequence of per-file replacements does not atomically select the complete bundle.

### Replace a directory named `baseline` atomically

Rejected. Replacing non-empty directories atomically is not consistently supported across target filesystems, especially Windows. An immutable recording directory plus a small replaceable pointer provides a narrower atomic operation.

### Treat every captured execution failure as an invalid recording

Rejected. The failure may be the expected behavior under test. Recording integrity, execution outcome and contract verification are separate facts.

## Validation evidence

[Java 21's FileLock documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileLock.html) explains the JVM scope of file locks and why writers must cooperate. [Git's attribute rules](https://git-scm.com/docs/gitattributes) describe checkout conversion and path-specific overrides.

SPAN-2 covered in-memory interactions only. SPAN-8 must demonstrate collision handling across threads and JVMs and digest stability after checkout. SPAN-13 must demonstrate that failed pointer replacement preserves the previous baseline.
