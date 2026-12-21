# ADR-002: Request Identity, Matching and Drift Policies

**Status:** Accepted  
**Date:** 2026-12-18  
**Decision owners:** SpanCase maintainers

## Context

Replay must return the response belonging to a logical operation even when request payloads drift. Request fingerprints cannot safely identify an interaction: a prompt change should be reported as drift without selecting a different response. Provider request IDs and model-generated tool-call IDs are also unsuitable as primary identity because they may be regenerated, omitted or scoped to one provider response.

Selecting the next recorded interaction by event order is unsafe when execution skips, repeats or reorders operations. Matching therefore needs a logical address, semantic validation, and fail-closed behavior when the address is missing or ambiguous.

## Decision

### Logical interaction address

Each interaction has a logical address independent of request/response payloads and runtime-generated IDs:

```text
scenario key
  / parent logical invocation key
  / stable operation key
  / optional stable occurrence key
```

- The scenario key is stable across recordings of the same scenario.
- The parent key identifies the logical invocation that caused this interaction; the scenario root is the parent of top-level work.
- The operation key identifies the stable role of the operation, such as `customer-agent.model-turn` or `lookup-customer`.
- A stable occurrence key is supplied by the integration or application when the same operation may occur more than once and repetitions can diverge. It should name the semantic occurrence, not copy a request fingerprint or provider ID.
- If the operation is known to occur at most once under its parent, the occurrence key may be omitted. Repeated operations must declare one of two policies: `STABLE_KEY`, which supplies a semantic occurrence key, or `POSITIONAL`, which assigns a zero-based occurrence index because order and count are declared invariant. A positional index identifies a position, not a semantic occurrence; it cannot protect against a skipped earlier repetition. Applications that need safe replay under such divergence must use `STABLE_KEY`.
- Reusing an address without an occurrence key or declared `POSITIONAL` policy is an identity error. Recording must reject the duplicate instead of creating an ambiguous fixture.

The address is scoped to the scenario and is comparable across executions. An execution ID still distinguishes concrete runs. Event IDs distinguish individual event records and are not used to select a response. Event sequence numbers describe observed order only.

Assign the logical address when the interaction begins and retain it through completion or failure. A failed operation does not receive a new logical address; its outcome is recorded against the same invocation. Child tool invocations retain the parent model invocation address, and retries retain the model invocation address while receiving distinct attempt numbers and event IDs.

### Model calls and retries

- Match a model interaction by its full logical address. Do not use a request fingerprint, provider request ID, tool-call ID, timestamp or event sequence as identity.
- Check [matching compatibility](ADR-007-privacy-and-redaction.md#matching-compatibility) before comparing fingerprints. If rule identifiers differ or are missing, recompute both under the same current rules when complete permitted inputs exist. Disregard any stored fingerprint whose required inputs are now withheld.
- After selecting the interaction, apply the drift policy to the permitted request data under [ADR-007](ADR-007-privacy-and-redaction.md). `IGNORE` skips comparison. For a difference or unavailable comparison, `WARN` (default) reports and continues, while `FAIL` stops before substitution.
- Capture and replay semantics apply at the SpanCase interception boundary. Provider-internal retries below that boundary are opaque: record the final response, or the final exception if the boundary call fails. Do not claim to record or replay hidden provider attempts. A future provider-specific integration may expose them as additional diagnostics.
- Every model call crossing the boundary is a new logical interaction by default, including a call made by application retry code. An application may explicitly mark calls as attempts in one retry group by reusing the same logical address and assigning an increasing attempt index. Do not infer retry grouping from equal requests, timing, or adjacency.
- For an explicitly grouped retry, record the outcome of each boundary attempt (response or exception) under the one logical interaction. Replay consumes the recorded attempt outcomes in order within that group: it reproduces the failed attempt so the caller's retry logic runs, then supplies the subsequent recorded outcome. Each attempt outcome is consumed at most once. A request for an unrecorded attempt fails; attempts are not treated as additional logical interactions.
- A new model turn initiated by orchestration is a new logical interaction, even when its request is identical to an earlier turn, unless the caller explicitly declares it to be an attempt in a retry group.

### Tool calls and framework IDs

- Address a tool invocation by its parent model interaction plus a stable tool-operation key and, where necessary, a stable occurrence key within that model response.
- After selecting by address, require the tool name and canonicalized arguments to match. A material name or argument difference is a mismatch; only explicitly configured normalization may remove known volatile values.
- If required tool data is omitted, redacted or `PARTIAL`, fail with `RECORDING_PAYLOAD_UNAVAILABLE` before normalisation or consumption. A redaction marker can never establish equality.
- Tool retries follow the same boundary rule: retries hidden inside a tool implementation are opaque and only the final result/exception is observed; an additional tool execution crossing the SpanCase boundary is a new logical interaction unless the caller explicitly groups it as another attempt. Explicitly grouped tool attempts record and replay each result/exception in attempt order.
- Framework/provider tool-call IDs are opaque correlation metadata, not logical identity. Do not fail solely because an ID differs when the logical address is unique and name/arguments match.
- Preserve the recorded framework ID when replaying the recorded assistant response and constructing its tool-result message. If an adapter must substitute a different runtime ID, maintain an explicit per-response mapping from that ID to the logical tool invocation. Fail if mapping by address, name and arguments is ambiguous or inconsistent; never guess from event order alone.
- The LangChain4j `ToolExecutor` exposes the tool-call ID. Spring AI `ToolCallback` does not, so a Spring adapter must correlate callback execution through the enclosing model response/tool loop or tool manager.

### Divergent execution and consumption

- Resolve every replay request by logical address, regardless of event completion order. Initial supported replay remains sequential.
- Resolve a logical interaction once. For a non-retry interaction, its single recorded outcome may be consumed once. For an explicitly grouped retry, resolve the shared logical address and consume each `(logical address, attempt index)` outcome once, in attempt order. Never fall through to the next recorded interaction or attempt when an address/index is missing or already consumed.
- At the end of replay, report recorded interactions that were not consumed. These represent skipped recorded behavior; they do not shift the identity of later interactions. Also report unconsumed outcomes within a retry group.
- An extra runtime interaction without a recorded address fails immediately, and a repeated call cannot consume an already-used non-retry outcome or attempt outcome.
- Reordered interactions with distinct stable addresses resolve independently; their observed order remains available to contract evaluation and behavioral diff. A repeated operation identified only by ordinal is safe only while its count/order remains invariant.

### Deterministic diagnostics

Failures and drift reports use stable codes and include the scenario, logical address, event/sequence references where available, and a concise expected-versus-observed summary:

| Code | Condition |
|---|---|
| `REPLAY_UNMATCHED_INTERACTION` | No recording exists for the requested logical address. |
| `REPLAY_AMBIGUOUS_INTERACTION` | More than one recorded interaction has the requested address. |
| `IDENTITY_OCCURRENCE_REQUIRED` | A repeated operation has no stable occurrence key and no declared positional policy. |
| `REPLAY_DUPLICATE_CONSUMPTION` | The same non-retry interaction outcome or retry attempt outcome was requested more than once. |
| `REPLAY_UNMATCHED_ATTEMPT` | A retry group requested an attempt for which no outcome was recorded. |
| `REPLAY_TOOL_MISMATCH` | The addressed tool name or canonical arguments differ. |
| `REPLAY_TOOL_ID_UNRESOLVED` | A framework tool-call ID cannot be correlated unambiguously with the addressed tool invocation. |
| `REPLAY_UNCONSUMED_INTERACTION` | Replay completed with a recorded interaction that was never requested. |
| `REPLAY_UNCONSUMED_ATTEMPT` | Replay completed before consuming all outcomes recorded for an explicit retry group. |
| `MODEL_REQUEST_DRIFT` | The addressed model interaction matched, but its canonical request changed. This is governed by the configured drift policy. |
| `MODEL_REQUEST_DRIFT_UNAVAILABLE` | The addressed model interaction matched but lacks comparable request evidence. |

Diagnostics may identify a safe field path and the reason for a difference. Exclude sensitive values and hashes of withheld data as required by ADR-007.

## Consequences

### Positive consequences

- Prompt and model-request drift can be reported without selecting a response by fingerprint.
- A missing interaction cannot shift later recorded responses.
- Tool IDs can change without becoming logical identity, while framework message correlation remains intact.
- Distinct operations can be replayed independently of event completion order and compared by observed order.
- Errors are stable enough for JUnit reports and automated tooling.

### Negative consequences

- Safe replay of repeated operations under divergent control flow may require an explicit occurrence key from application code or an adapter.
- Automatic visibility into provider-internal retries is outside the initial adapter boundary; reliable attempt-by-attempt replay requires an explicit retry-group signal at that boundary.
- Framework adapters must track parent/child addresses and translate opaque tool IDs when they reconstruct message sequences.
- The core cannot infer semantic correspondence between two repeated, otherwise indistinguishable calls. It must report this limitation rather than claim safe matching.

## Alternatives considered

### Match by request fingerprint

Rejected. Prompt and configuration changes are expected drift, and a changed request must not select a different interaction.

### Consume the next event in sequence

Rejected. A skipped or repeated interaction can shift all subsequent responses and return plausible but unrelated data.

### Match by provider or model-generated IDs

Rejected as primary identity. These IDs may be absent or regenerated. They remain useful as opaque correlation metadata within a single interaction.

### Match only by operation name and ordinal

Retained only as a constrained default for repeated operations whose multiplicity/order is invariant. It does not safely identify semantic occurrences after a skipped repetition.

## Validation evidence

The SPAN-2 spike demonstrated that replaying the recorded model response preserves LangChain4j and Spring AI tool-call IDs without rewriting them. It also showed that the LangChain4j executor receives an ID while Spring AI's callback does not. See [`spikes/framework-interception/RESULTS.md`](../../spikes/framework-interception/RESULTS.md). This ADR defines the framework-neutral logical identity and the correlation requirements that the spike intentionally did not implement.
