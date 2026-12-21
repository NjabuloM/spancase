# ADR-007: Privacy and redaction

**Status:** Accepted

**Date:** 2026-12-21

**Decision owners:** SpanCase maintainers

## Context

A customer identifier can appear in a tool argument, a model response that requested the tool, and a later prompt. Removing it from only one place leaves copies in the fixture. Replacing it with the same marker in two calls can also make different requests appear equal. SpanCase needs to say which evidence survives capture and which operations that evidence supports.

## Decision

### Defaults and configuration

Start every scenario with metadata capture only. Keep generated event and execution IDs, safe logical keys, event kinds, ordering, attempt numbers, timing, provenance and outcome codes. Use non-sensitive labels for scenario, operation and occurrence keys. Never derive keys or filenames from prompts, arguments or customer data. Exclude arbitrary provider metadata and raw exception text by default.

Developers opt in per scenario to model requests, model responses, tool arguments, tool results, structured failures and final application outputs independently. Before execution, show the enabled categories and expected replay limitations without printing values. For an offline fixture, use synthetic data and enable the responses, tool arguments, results and failure details needed by the scenario. Enable model requests as well to check prompt drift.

Always exclude authentication headers, credential settings and API keys from adapter capture. No opt-in overrides this exclusion. Apply built-in rules for common secret fields and patterns, including passwords, access tokens, bearer credentials and private key blocks. Scenario rules can add field paths and text patterns. Apply these protections to all captured copies, including message history, tool calls inside model responses and diagnostic metadata.

Inspect JSON member names as well as values. Treat dynamic map keys as sensitive unless the scenario identifies them as safe and they pass mandatory checks. For an unsafe key, withhold the entire entry and record only a redaction reason on the containing map. Never copy the key into a field path, a diagnostic or a fingerprint. If the map cannot safely represent the omission, redact the entire map.

### Processing order

1. **Select.** At the interception boundary, take an in-memory copy of the allowed data. Leave the live request and result untouched. Discard excluded categories before serialisation.
2. **Redact.** Apply mandatory and scenario rules recursively to the copy before writing any bytes, including staging files. Track availability separately for each payload and referenced component. The most restrictive rule wins. For example, allowing model requests alone must never enable tool results embedded in message history. If a nested value cannot be separated safely, withhold the enclosing payload.
3. **Fingerprint.** Check that every required request input is available, then apply explicit normalisation, canonicalise and compute the request fingerprint. If any required input is unavailable, omit the fingerprint and record the reason. Never hash a suppressed value or a redaction marker as a substitute. Keep matching normalisation separate from the recorded data used to reconstruct responses.
4. **Persist.** Write only approved content and availability metadata. Record the policy version, enabled categories and safe rule identifiers in the manifest. Keep rule expressions, matched values and secret configuration out of the bundle. Compute [ADR-004](ADR-004-recording-and-baseline-lifecycle.md) integrity digests over the final stored bytes.
5. **Read and compare.** Validate integrity, then apply current redaction rules in memory to recorded and incoming data. Capture switches govern new writes, so reading a fixture does not require enabling payload capture again. Stricter rules can withhold additional values. Looser rules cannot restore them. Select by [ADR-002 logical address](ADR-002-request-identity-and-replay-matching.md#logical-interaction-address) before checking [matching compatibility](#matching-compatibility).

### Availability

Represent availability explicitly in each event. A literal JSON `null`, empty string or empty object can be a captured value. Never infer availability from its contents.

| State | Meaning | Stored representation |
|---|---|---|
| `CAPTURED` | The permitted value is complete. | Inline value or verified external payload reference. |
| `OMITTED` | Capture was disabled for this value. | State and safe reason only. |
| `REDACTED` | A protection rule withheld the value. | State and safe rule identifier only. |
| `PARTIAL` | A retained object or array has at least one unavailable descendant. | Derived from child states and safe evidence of withheld entries. |

For a wholly withheld value, keep its `OMITTED` or `REDACTED` state. For retained containers, derive availability from the leaves upwards after capture and again after applying the current policy. Any `OMITTED`, `REDACTED` or `PARTIAL` child, or a suppressed map entry, makes its parent `PARTIAL`. Otherwise the container is `CAPTURED`, including an originally empty container. Preserve array positions so a withheld element cannot shift later elements. Never persist an independent parent flag that can contradict the children.

Consumers may use complete fields of a `PARTIAL` object independently. A contract checking a captured country can run even if the email is redacted. A contract requiring the email or the complete object lacks evidence. A missing or corrupt file declared as captured fails bundle validation regardless of which fields a consumer needs.

### Matching compatibility

For stored request fingerprints, include a `matching` object in the manifest with `canonicalisationVersion`, `normalisationProfile` and `normalisationVersion`. Use stable, non-sensitive identifiers, including a versioned identity profile when no normalisation is configured. A change to the effective rules or their parameters requires a new version. Keep rule expressions and values out of the manifest.

For a requested comparison (`IGNORE` skips the drift check), use the following steps.

1. Check availability first. If the current policy withholds a required fingerprint input on either side, disregard any stored fingerprint and apply the unavailable drift policy. A version match cannot override redaction.
2. Reuse a recorded fingerprint only when all three identifiers match the current settings exactly and its inputs remain permitted and unchanged by current redaction.
3. If metadata is missing, differs or cannot establish compatibility, recompute both fingerprints in memory from complete permitted inputs under the same current rules. If either side lacks those inputs, report the comparison as unavailable according to the drift policy. A profile change alone never establishes drift.

Tool replay always requires complete arguments. Apply the same current canonicalisation and explicit normalisation rules to both sides after checking completeness. Never use a model fingerprint to authorise a tool match.

### Behaviour when evidence is unavailable

Before invoking any model or tool, check the recording for all inputs required by the selected strategies, including grouped retry attempts. Apply the rules below to any known gaps. For gaps detectable only when the current request arrives, apply the same rules at that boundary before consuming the affected outcome. Never substitute a placeholder, regenerate data or fall back to live execution.

| Operation | Required behaviour |
|---|---|
| Recorded model response, tool result or failure | Reconstruct only if every required field is available. Otherwise fail with `RECORDING_PAYLOAD_UNAVAILABLE` under every drift policy. |
| Recorded tool matching | Require the tool name and complete arguments on both sides. Missing evidence, including `PARTIAL` arguments, fails with `RECORDING_PAYLOAD_UNAVAILABLE` before normalisation. A different name or material argument difference fails with `REPLAY_TOOL_MISMATCH`. |
| Model request drift | If a comparable fingerprint is unavailable, `IGNORE` skips the check, `WARN` (default) reports `MODEL_REQUEST_DRIFT_UNAVAILABLE` and allows an otherwise valid replay, and `FAIL` stops with that code. Reserve `MODEL_REQUEST_DRIFT` for an observed difference. |
| Behavioural diff | Compare fields available on both sides and report unavailable fields separately. Preserve observed differences, but never infer whole-object equality from matching siblings. If Diff uses recorded tools, strict tool matching still applies. |
| Contracts and promotion | A live contract may use inputs available in memory. When evaluating recorded events, missing required evidence yields `NOT_EVALUATED`. This blocks `update` under ADR-004 even if the live evaluation passed. |

### JUnit and promotion outcomes

Keep each contract result separate from the overall test outcome. A single applicable contract with insufficient evidence fails the test by default even if all other contracts pass. Emit `CONTRACT_EVIDENCE_UNAVAILABLE` with the safe contract ID, event reference where available and reason. Preserve `NOT_EVALUATED` in the report so the failure is distinguishable from a behavioural violation.

| Contract result | Default JUnit behaviour | Promotion under ADR-004 |
|---|---|---|
| `PASSED` | Satisfies this contract. | Satisfies this contract's gate. |
| `FAILED` | Fail for a behavioural violation. | Block. |
| `NOT_EVALUATED` because required evidence is missing | Fail for insufficient evidence. | Block. |
| `SKIPPED` | Report the intentional skip according to explicit configuration. | Block. |

The insufficient-evidence rule applies to configured, applicable contracts. An event without an applicable contract does not fail the test by itself. Missing evidence must never trigger an implicit skip.

### Failure handling and disclosure

Validate rule configuration before starting the scenario. If configuration is invalid, a redactor fails, or a selected format cannot be inspected safely, stop the operation with `CAPTURE_POLICY_ERROR`. Do not publish the candidate or change the baseline. A successful rule match is an ordinary redaction and can produce a valid, limited recording.

Use the same restrictions for logs, JUnit failures, comparison reports, telemetry and exceptions raised by SpanCase. Report the diagnostic code, safe scenario/event reference, category, availability reason and corrective action. Suppress raw payloads, source exceptions, dynamic field names, matched text and hashes of withheld values. Use generated references if identifiers themselves are unsafe.

For example, a replay diagnostic can say `RECORDING_PAYLOAD_UNAVAILABLE event=E7 category=tool.arguments state=REDACTED` and recommend recording a synthetic scenario with complete arguments. Keep the original arguments out of the message.

Rules can miss unfamiliar secrets, personal information or business data in free text. Review the whole bundle, including external payloads, before committing it. These controls apply to SpanCase outputs. Application, provider and tool logging have their own policies.

## Consequences

Metadata alone supports checks such as invocation counts. Reproducible offline fixtures require deliberate capture, and teams may need to record a new synthetic scenario when a required input is unavailable. A structurally valid recording may support only a subset of comparisons.

## Alternatives considered

- **Capture everything and scrub on export.** Rejected because raw data could reach temporary files and failure reports before export.
- **Fingerprint the original values before redaction.** Rejected because this would persist derived evidence of values the policy withheld.
- **Compare redaction markers as ordinary values.** Rejected because two different tool arguments could then select the same recorded result.

## Validation evidence

The [SPAN-2 spike](../../spikes/framework-interception/RESULTS.md) established where adapters can observe model and tool calls. It did not exercise redaction. The following design walkthroughs define expected outcomes for implementation.

| Scenario | Expected outcome |
|---|---|
| Only metadata was recorded for a two-call scenario. | A count contract can use both events. Offline model replay stops before the first call. |
| A prompt is omitted but the recorded text response is complete. | Default replay returns the response with a drift availability warning. Strict drift checking stops before substitution. |
| A rule removes a customer ID from tool arguments also present in assistant history. | Both copies lose the ID. Neither a complete assistant tool call nor a strict argument match can be reconstructed. |
| A live output contract passed but the stored output was redacted. | Promotion re-evaluates to `NOT_EVALUATED` and preserves the prior baseline. |
| A redactor throws while processing an external payload. | No raw bytes reach staging, the diagnostic excludes the exception text, and no candidate is published. |
| A customer email is a dynamic JSON map key. | Neither the persisted payload nor diagnostics, including field paths, contain the email. |
| Nested tool arguments retain a country and redact an email. | Both the nested object and its parent are `PARTIAL`. A country contract can run and Diff can compare countries. Complete tool matching fails. |
| A permitted JSON field explicitly contains `null`. | It remains `CAPTURED` and a contract can check it for null. |
| A stricter privacy rule withholds a previously fingerprinted input. | Ignore the stored fingerprint even with matching versions. Apply `IGNORE`, `WARN` or `FAIL` for unavailable drift evidence. |
| The normalisation profile now excludes request IDs as well as timestamps. | Recompute both fingerprints from complete permitted inputs under the new profile. If that is impossible, treat the comparison as unavailable. |
| A call-count contract passes, but a configured output schema contract lacks the recorded output. | JUnit fails with `CONTRACT_EVIDENCE_UNAVAILABLE`. The results remain `PASSED` and `NOT_EVALUATED`. Promotion is blocked. |
| A retry group has a redacted first failure and a complete second response. | Preflight fails with `RECORDING_PAYLOAD_UNAVAILABLE` before consuming either attempt. |
