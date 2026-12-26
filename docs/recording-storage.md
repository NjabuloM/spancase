# Recording storage

[RecordingStore](../spancase-core/src/main/java/dev/spancase/core/recording/RecordingStore.java) accepts an ordered list of immutable [execution events](ADR/ADR-001-execution-event-model.md). Each `record` call produces a candidate for review. Only an [explicit update](junit-scenarios.md#approve-a-baseline) changes `baseline.json`.

## Record a scenario

The following example assumes `events` belong to scenario `lookup` and execution `run-1`. The default constructor captures safe metadata only. Omitted payloads support checks such as counting tool calls, but cannot supply responses for replay.

```java
var store = new RecordingStore(Path.of("fixtures"), "lookup");
var candidate = store.record("run-1", ExecutionEvent.Outcome.SUCCEEDED, events);
var loaded = store.load(candidate.recordingId());
```

Use synthetic data to opt into payload capture. This example permits model inputs and outputs and externalises complete values. Embedded tool results remain disabled. The example uses an explicit recording ID so a repeat attempt demonstrates collision protection.

```java
var policy = new CapturePolicy(
        Set.of(Category.MODEL_REQUEST, Category.MODEL_RESPONSE),
        Set.of("messages", "role", "content", "country", "contact", "email", "answer"),
        Map.of("answer", Category.TOOL_RESULT),
        Set.of("contact.email"),
        Map.of("synthetic-customer", "CUSTOMER-[0-9]+"));
var store = new RecordingStore(Path.of("fixtures"), "lookup", policy);
var candidate = store.record("review-1", "run-1", ExecutionEvent.Outcome.SUCCEEDED,
        events, RecordingStore.Storage.EXTERNAL);
var checked = store.forPromotion("review-1", Set.of(ExecutionEvent.Kind.MODEL_RESPONSE));
```

Import `dev.spancase.core.event.ExecutionEvent`, `dev.spancase.core.recording.RecordingStore`, `dev.spancase.core.recording.CapturePolicy` and its nested `Category`. The other types come from `java.nio.file` and `java.util`.

Use a trusted local fixture root. Scenario and recording IDs occupy single portable path components of up to 128 characters. Start with a letter, digit or underscore. Subsequent characters may also include dots and hyphens. Avoid trailing dots and Windows device names. Event labels must be safe identifiers. Never derive labels, rule IDs or filenames from payloads.

## Configure capture

- Inspect `policy.enabled()` before execution. Missing response, argument, result or failure evidence can prevent replay. Missing requests limit drift checks.
- Supply approved field names explicitly. Use simple labels without dots. Unapproved and sensitive entries leave only a rule ID on the containing object. Redaction paths match suffixes of nested field paths, ignoring array indices. Text rules use Java regular expressions and apply to every copy, including keys. Rule expressions stay out of the manifest.
- Declare additional embedded categories by field name. The store recognises common history roles, argument fields, results and failures. Adapters must classify custom message shapes, exclude credentials and supply structured values. Withhold any copy that cannot be separated safely. The store conservatively redacts text resembling an encoded JSON object or string array.
- Include `role` in the approved keys for messages. The store treats objects with a `role` field and objects in `message`, `messages`, `history`, `messageHistory` or `chatHistory` as messages. A missing, withheld, null or unknown role causes the entire message to be withheld. This preserves its position and prevents fingerprinting the incomplete request.
- Plain text in those message fields is withheld unless the adapter explicitly classifies the field with an embedded category. Only declare a field category if it applies to every text entry. For mixed histories, supply structured messages with roles. Keep the classification when reading to retain the text. JSON nulls retain their positions and remain captured.
- Reading verifies the stored bytes and reapplies current protections in memory. Keep the approved key set when reading structured data. Capture switches affect new writes only. Stricter rules can remove evidence, and relaxed rules cannot recover withheld data.
- Inspect every fixture before committing it. Pattern matching can miss unfamiliar credentials or sensitive free text. See [ADR-007](ADR/ADR-007-privacy-and-redaction.md).

## Inspect a candidate

Under `fixtures/lookup/recordings/review-1/`, the store writes these files.

| File | Contents |
|---|---|
| `manifest.json` | Format, schema, identifiers, creation time, producer, outcome, capture policy, counts, references and digests |
| `events.jsonl` | UTF-8 event objects with a single LF after each one. An empty stream has zero bytes. |
| `payloads/N.txt` | Optional captured UTF-8 string, with its original line endings |
| `payloads/N.json` | Optional canonical payload wrapper for other complete values |

`N` is the one-based event line. The reference in an event, for example `{"reference":"payloads/2.txt"}`, must match its manifest entry. Incomplete payload trees remain inline so each unavailable field retains its reason. External values follow the same [codec limits](ADR/ADR-001-execution-event-model.md#codec-limits). Preserve the [Git attributes](../.gitattributes) when moving fixtures to another repository.

Only a complete, permitted model request gets a fingerprint. The `model-request-v2` profile hashes input coverage, provider, model and canonical payload using SHA-256. The manifest records the canonicalisation, normalisation profile and normalisation version. The recording exposes compatible fingerprints by event sequence after current privacy checks. The [request matcher](request-matching.md) can recompute older fingerprints when both sides still have complete, comparable evidence.

## Validation and publication

Each tool call needs a successful model response from its parent before the call begins. For repeated operations under one parent, use distinct stable keys throughout or consecutive positions starting at zero. Each parent and operation has its own sequence. Grouped retries retain the original address and do not advance the position. A successful retry can supply the parent response for a tool call.

The store validates scenario and execution IDs, event ordering, unique identities, parent links and paired attempts both before and after applying privacy rules. A request and its outcome must agree on the target even if masking would hide the difference. The first resolved target applies throughout a retry group, including across setup failures.

Only approved events reach staging. The store writes a temporary sibling, closes the event and payload files, hashes their exact bytes, writes the manifest last and reads the staged bundle back. Both the real-directory JVM mutex and exclusive file lock cover the destination check and atomic move. Keep the shared lock file in place. Cooperating writers are required. See [ADR-004](ADR/ADR-004-recording-and-baseline-lifecycle.md#publication-lock).

Each load verifies the sealed bundle afresh. A digest detects differences relative to the manifest. It cannot authenticate a bundle whose manifest was also replaced. The current store holds a recording and its event stream in memory, so use it for bounded test fixtures.

`forPromotion` performs the storage checks and requires complete payloads for every occurrence of the selected kinds, including retries. A failed execution may still be completely recorded. Calling `update` reloads the candidate and re-evaluates the supplied contracts before publishing the pointer. Inspect `RecordingException.code()`, `scenarioId()`, `recordingId()`, `contractResults()` and `eventNumber()` for failures. Event number zero denotes a bundle-level problem.

## Validation evidence

[RecordingStoreTest](../spancase-core/src/test/java/dev/spancase/core/recording/RecordingStoreTest.java) covers privacy, corruption, compatibility and incomplete evidence. [PublicationTest](../spancase-core/src/test/java/dev/spancase/core/recording/PublicationTest.java) races threads and separate JVMs, checks lock and move failures, and compares exact bytes after Git checkouts with automatic CRLF conversion enabled and disabled. The symlink test requires permission to create symbolic links.
