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

### Processing order

1. **Select.** At the interception boundary, take an in-memory copy of the allowed data. Leave the live request and result untouched. Discard excluded categories before serialisation.
2. **Redact.** Apply mandatory and scenario rules recursively to the copy before writing any bytes, including staging files. Track availability separately for each payload and referenced component. The most restrictive rule wins. For example, allowing model requests alone must never enable tool results embedded in message history. If a nested value cannot be separated safely, withhold the enclosing payload.
3. **Fingerprint.** For a complete permitted model request, apply explicit normalisation, canonicalise and compute the request fingerprint. If any required input is unavailable, omit the fingerprint and record the reason. Never hash a suppressed value or a redaction marker as a substitute. Keep matching normalisation separate from the recorded data used to reconstruct responses.
4. **Persist.** Write only approved content and availability metadata. Record the policy version, enabled categories and safe rule identifiers in the manifest. Keep rule expressions, matched values and secret configuration out of the bundle. Compute [ADR-004](ADR-004-recording-and-baseline-lifecycle.md) integrity digests over the final stored bytes.
5. **Read and compare.** Validate integrity, then apply current redaction rules in memory to recorded and incoming data. Capture switches govern new writes, so reading a fixture does not require enabling payload capture again. Stricter rules can withhold additional values. Looser rules cannot restore them. Select by [ADR-002 logical address](ADR-002-request-identity-and-replay-matching.md#logical-interaction-address). Compare only if both sides have the required inputs and compatible canonicalisation and normalisation rules. Disregard an existing fingerprint if its inputs are now withheld.

### Availability

Represent availability explicitly in each event. A literal JSON `null`, empty string or empty object can be a captured value. Never infer availability from its contents.

| State | Meaning | Stored representation |
|---|---|---|
| `CAPTURED` | The permitted value is complete. | Inline value or verified external payload reference. |
| `OMITTED` | Capture was disabled for this value. | State and safe reason only. |
| `REDACTED` | A protection rule withheld the value. | State and safe rule identifier only. |

For a partially retained object, mark availability on its fields. Safe siblings can still be used independently. Never mark the entire object as `CAPTURED` if a child was withheld. A missing or corrupt file declared as captured fails bundle validation, even if the current operation could otherwise proceed.

### Behaviour when evidence is unavailable

Before invoking any model or tool, check the recording for all inputs required by the selected strategies, including grouped retry attempts. Apply the rules below to any known gaps. For gaps detectable only when the current request arrives, apply the same rules at that boundary before consuming the affected outcome. Never substitute a placeholder, regenerate data or fall back to live execution.

| Operation | Required behaviour |
|---|---|
| Recorded model response, tool result or failure | If reconstruction requires withheld data, fail with `RECORDING_PAYLOAD_UNAVAILABLE`. This applies under every drift policy. |
| Recorded tool matching | Require the tool name and complete canonical arguments on both sides. Missing evidence fails with `RECORDING_PAYLOAD_UNAVAILABLE`. A known difference fails with `REPLAY_TOOL_MISMATCH`. Redaction never acts as a wildcard or an implicit normalisation rule. |
| Model request drift | If a comparable fingerprint is unavailable, `IGNORE` skips the check, `WARN` (default) reports `MODEL_REQUEST_DRIFT_UNAVAILABLE` and allows an otherwise valid replay, and `FAIL` stops with that code. Reserve `MODEL_REQUEST_DRIFT` for an observed difference. |
| Behavioural diff | Mark affected categories unavailable and compare independent evidence such as counts and order. Never report equality for withheld values. If Diff uses recorded tools, the strict tool matching rule still applies. |
| Contracts and promotion | A live contract may use inputs available in memory. When evaluating recorded events, missing required evidence yields `NOT_EVALUATED`. This blocks `update` under ADR-004 even if the live evaluation passed. |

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
