# SpanCase

### Agent Testing for Java

**Record. Replay. Verify.**

| Property | Value |
|---|---|
| Specification version | 0.2.0 |
| Status | Proposed |
| Project status | [0.1.0 released](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0) · `0.2.0-SNAPSHOT` in development |
| Primary language | Java |
| Minimum Java version | Java 21 |
| Build system | Maven |
| Testing integration | JUnit 5 |
| Initial agent framework | LangChain4j |
| License | Apache License 2.0 |
| Repository | `spancase` |

---

# 1. Purpose

SpanCase is a Java-first testing framework for making AI-agent executions reproducible, testable and verifiable.

AI agents introduce non-determinism into conventional application architectures through model-generated decisions, dynamic tool selection, external service interactions and multi-step execution.

Traditional unit and integration testing approaches do not adequately address these characteristics.

SpanCase provides three complementary testing capabilities:

1. **Replay:** Reproduce recorded agent executions without invoking live models or external services.
2. **Verify:** Execute agents against live models and evaluate their behaviour against deterministic contracts.
3. **Diff:** Compare new agent executions against approved behavioural baselines to identify changes introduced by modifications to prompts, models, tool definitions or orchestration logic.

The framework captures agent execution events, manages versioned recordings, evaluates behavioural contracts and produces structured regression reports.

SpanCase integrates with the Java testing ecosystem, particularly JUnit 5, while maintaining framework-neutral core abstractions.

SpanCase is designed around its own framework-neutral execution model, recording format and testing semantics. OpenTelemetry is a complementary interoperability integration that may provide trace correlation and compatibility with existing observability infrastructure. It is not required for recording, replay, contract evaluation or behavioural comparison.

## 1.1 Guiding principle

Agent execution should be reproducible. Agent behaviour should be verifiable. Behavioural changes should be understandable.

## 1.2 Product positioning

SpanCase is a testing framework, not an agent framework, observability platform or model evaluation service.

Its primary responsibility is to help engineering teams establish confidence in the observable behaviour of AI-agent applications throughout development and delivery.

---

# 2. Problem statement

Engineering teams adopting AI agents face several challenges.

### 2.1 Non-deterministic execution

Model-generated responses and tool-selection decisions can vary between executions, making conventional regression testing unreliable.

### 2.2 Expensive integration testing

Repeatedly invoking external models and business systems increases testing costs and introduces environmental dependencies.

### 2.3 Behavioural regressions

Changes to prompts, tool descriptions, model versions, framework dependencies or orchestration logic can introduce unexpected changes in agent behaviour.

### 2.4 Limited testing abstractions

Traditional HTTP mocking and request-recording tools operate primarily at the transport boundary.

Although useful, they do not inherently understand agent execution semantics, including model decisions, tool selection, invocation sequences and behavioural constraints.

### 2.5 Insufficient behavioural verification

A successful HTTP response or valid final answer does not necessarily establish that an agent behaved correctly.

An agent might reach the expected result while invoking unnecessary tools, violating execution constraints or accessing resources it should not have accessed.

SpanCase addresses these challenges by introducing testing abstractions that operate at the agent execution boundary.

---

# 3. Objectives

SpanCase aims to:

1. Record observable interactions during agent execution.
2. Create portable, versioned execution recordings.
3. Support deterministic offline replay.
4. Allow model and tool execution strategies to be configured independently.
5. Provide reusable, deterministic behavioural contracts.
6. Evaluate live agent executions against those contracts.
7. Compare new executions against approved behavioural baselines.
8. Identify model-request drift and changes in tool-selection behaviour.
9. Integrate naturally with Java, Maven and JUnit 5.
10. Provide a foundation for framework integrations beyond LangChain4j.

The framework should remain lightweight, developer-friendly and usable without a hosted service.

---

# 4. Testing model

SpanCase provides three primary execution modes.

## 4.1 Replay

**Purpose:** Deterministic testing of application and orchestration behaviour.

| Component | Execution strategy |
|---|---|
| Model interactions | Recorded |
| Tool interactions | Recorded by default |

Replay supplies previously recorded model responses and tool results to the agent.

The objective is to reproduce a known execution and test application logic surrounding model and tool interactions.

Typical areas covered include:

- Response parsing and mapping.
- Orchestration logic.
- Application state management.
- Memory management.
- Guardrails implemented in application code.
- Error handling.
- Output generation and transformation.

Characteristics:

- Does not require model-provider credentials.
- Does not invoke external tools by default.
- Produces repeatable results from the same recording and application version.
- Detects unexpected or unmatched interactions.
- Evaluates configured behavioural contracts.

**Important limitation:** Replay does not test how a new model, modified prompt or changed tool description would influence model decisions. The recorded model responses are supplied as inputs.

Replay is therefore a mechanism for testing application behaviour against known model interactions, not a model-quality evaluation mechanism.

## 4.2 Verify

**Purpose:** Evaluate the behaviour of a live agent against executable contracts.

| Component | Execution strategy |
|---|---|
| Model interactions | Live |
| Tool interactions | Stubbed by default; real execution explicitly enabled |

The agent executes against an actual model provider.

Tool responses may be supplied by controlled stubs or, where explicitly configured, real integrations.

SpanCase captures the execution and evaluates its behaviour against deterministic contracts.

Examples include:

- The agent must not invoke a prohibited tool.
- The agent must invoke a required tool.
- The agent must not exceed an invocation budget.
- Tool arguments must satisfy a declared schema.
- An operation must occur before another operation.
- The agent must not produce an unexpected execution failure.
- The final structured response must satisfy a declared schema.

Verify is intended for scheduled testing, prompt changes, model upgrades and other situations where executing the real model is necessary.

Because model execution is non-deterministic, repeated execution may produce different trajectories. Contract evaluation must remain deterministic even when the input execution is not.

## 4.3 Diff

**Purpose:** Identify behavioural changes introduced by modifications to an agent.

| Component | Execution strategy |
|---|---|
| Model interactions | Live |
| Tool interactions | Recorded or stubbed by default |

Diff executes an agent against a controlled scenario and compares its observed behaviour with an approved baseline.

Potential changes include:

- Additional tool invocations.
- Missing tool invocations.
- Different tool-selection sequences.
- Modified tool arguments.
- Changes to model requests.
- Different structured outputs.
- Increased invocation counts.
- Increased execution cost or latency.
- New or unexpected execution failures.

Diff is particularly useful when evaluating:

- System prompt modifications.
- Tool-description changes.
- Model-provider or model-version changes.
- Agent framework upgrades.
- Orchestration changes.

The comparison engine must distinguish observable differences from actual contract violations.

A changed execution is not automatically a failed execution. Engineering judgement determines whether an acceptable behavioural change constitutes an approved new baseline.

### 4.4 Independent interaction strategies

Model execution and tool execution must be independently configurable.

SpanCase should not assume that every model interaction or tool invocation must use the same execution strategy.

The initial strategy types are:

| Interaction | Strategy | Description |
|---|---|---|
| Model | `LIVE` | Invoke the configured model provider. |
| Model | `RECORDED` | Supply the response from a recording. |
| Tool | `LIVE` | Execute the real tool implementation. |
| Tool | `RECORDED` | Supply the result from a recording. |
| Tool | `STUBBED` | Supply a developer-configured response. |
| Tool | `DENY` | Reject tool execution. |

The three primary execution modes define sensible default combinations. Advanced configuration may override these strategies.

Real tool execution must require explicit configuration. Replay must never silently fall back to a real tool implementation when a recording is missing or mismatched.

---

# 5. Core functionality

## 5.1 Execution recording

SpanCase must provide mechanisms for capturing observable agent execution events.

Initial capture targets:

- Model requests and responses.
- Provider and model metadata.
- Tool invocations.
- Tool names and arguments.
- Tool execution results.
- Tool execution failures.
- Execution sequence.
- Invocation relationships.
- Relevant timing information.
- Associated trace and span identifiers, where available.

Recording defaults to metadata only. Section 9 defines how to opt into payload capture for replay and comparison.

Recorded events must identify their provenance, distinguishing live interactions from replayed or stubbed interactions.

### Recording requirements

- Events must have stable identifiers.
- Recordings must use a versioned schema.
- Recording writes must be atomic.
- Recording metadata must be separated from semantic interaction data.
- Failed or incomplete recordings must not be promoted as valid baselines.
- Recording data must be suitable for source-control review.

## 5.2 Request identity and matching

Request matching is a fundamental part of SpanCase.

The framework must distinguish between:

1. Identifying the logical interaction being reproduced.
2. Determining whether the current request differs from the recorded request.

A request fingerprint alone must not be used as the interaction identifier.

### Model interaction matching

Model interactions should be matched using a stable logical invocation identity, such as:

- Scenario identifier.
- Parent invocation identifier.
- Logical operation identifier.
- Occurrence index where necessary.

Provider-generated request IDs and model-generated tool-call IDs must not be the sole source of logical identity.

Compute a canonical model request fingerprint only when all required inputs survive capture and redaction. If evidence is missing, record the reason the fingerprint is unavailable.

Follow [ADR-007 matching compatibility](docs/ADR/ADR-007-privacy-and-redaction.md#matching-compatibility). Reuse a stored fingerprint only if current privacy rules still permit its inputs unchanged and all matching identifiers agree. If compatibility is unknown or the rules differ, recompute both fingerprints using the same current rules and complete permitted inputs. If required evidence is unavailable, apply the drift policy below.

The fingerprint should consider relevant request properties, including:

- System and user messages.
- Tool definitions.
- Model identifier.
- Sampling parameters.
- Relevant model configuration.

Volatile or explicitly excluded fields may be normalised through configurable rules.

Once the logical invocation matches, apply the drift policy before returning a recorded response. Distinguish observed differences (`MODEL_REQUEST_DRIFT`) from insufficient evidence (`MODEL_REQUEST_DRIFT_UNAVAILABLE`).

### Model drift policies

| Policy | Comparable requests | Comparison unavailable |
|---|---|---|
| `IGNORE` | Skip the check. | Skip the check. |
| `WARN` | Report differences and continue. | Warn and continue. |
| `FAIL` | Fail on a difference. | Fail before substitution. |

Default policy: `WARN`.

This permits orchestration tests to remain useful after prompt modifications without incorrectly claiming that the modified prompt has been evaluated by the model.

### Tool interaction matching

Tool matching must be stricter.

The default matching criteria are:

1. Logical invocation identity.
2. Tool name.
3. Canonicalised tool arguments.

A materially changed tool invocation must be reported as a mismatch.

If a required name or argument is unavailable on either side, fail with `RECORDING_PAYLOAD_UNAVAILABLE`. Reject `PARTIAL` arguments before normalisation. Model drift policies never relax tool matching or response reconstruction requirements.

Developers may configure normalisation rules for known volatile values, such as generated timestamps or request identifiers.

Normalisation must be explicit. SpanCase must not silently treat materially different tool arguments as equivalent.

### Parallel invocation considerations

Interaction identity must not depend solely on the order in which asynchronous operations complete.

The recording model should represent invocation identity and parent-child relationships independently of event completion order.

Initial replay guarantees are restricted to sequential execution.

The event model should support future parallel execution without requiring a fundamental recording-format redesign.

### Logical identity and divergent replay

Logical interaction identity is defined independently of event order, request fingerprints, provider request IDs and model-generated tool-call IDs. The logical address consists of the scenario key, parent logical invocation key, stable operation key, and an optional stable occurrence key. Event sequence records observed order; it is not a response-selection key.

Model request fingerprints are compared only after a logical interaction is selected and are handled by the configured model drift policy. Tool replay additionally requires a matching tool name and canonical arguments. Framework tool-call IDs are opaque correlation metadata: preserve recorded IDs in replayed messages, or explicitly map regenerated IDs to a uniquely addressed tool invocation.

Replay must not fall through to the next event when an interaction is missing or already consumed. It must fail on unmatched, ambiguous, duplicate or materially mismatched interactions and report recorded interactions left unconsumed at completion. A repeated operation must declare either a stable semantic occurrence key or a positional policy asserting invariant count and order. SpanCase must reject repeated addresses without either policy; positional indices cannot safely identify occurrences after a skipped repetition.

Retry capture is limited to the supported interception boundary. Provider-internal retries hidden below that boundary are opaque; SpanCase records the final response or exception it observes. A new model/tool call is a new logical interaction unless the caller explicitly groups it as another attempt under the same logical address. Replay consumes each recorded attempt outcome once and reproduces its response or exception in attempt order.

See [ADR-002: Request Identity, Matching and Drift Policies](docs/ADR/ADR-002-request-identity-and-replay-matching.md) for the decision, diagnostic codes and detailed constraints.

## 5.3 Behavioural contracts

SpanCase must provide a deterministic API for defining assertions against observable agent behaviour.

Contracts must be independent of execution mode and reusable in Replay, Verify and Diff.

Initial assertion categories:

| Category | Example |
|---|---|
| Required invocation | `lookupCustomer()` must execute. |
| Prohibited invocation | `deleteCustomer()` must never execute. |
| Invocation count | `lookupCustomer()` must execute no more than twice. |
| Execution ordering | `lookupCustomer()` must execute before `createSupportTicket()`. |
| Argument validation | Tool arguments must satisfy a JSON schema. |
| Tool allowlist | Only approved tools may execute. |
| Output validation | Final structured output must satisfy a JSON schema. |
| Error handling | Unexpected tool execution failures must be absent. |
| Execution budget | Model calls, tool calls or total execution duration must remain within configured limits. |

Contracts should be expressed through an accessible Java API.

Natural-language evaluation using another LLM is excluded from the initial release.

Contract failures must identify the violated condition and the relevant execution event.

By default, JUnit fails a test if any configured, applicable contract lacks required evidence, even when other contracts pass. Report `CONTRACT_EVIDENCE_UNAVAILABLE` and retain `NOT_EVALUATED` for that contract. Reserve `FAILED` for observed violations. Report intentional skips according to configuration. See [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md#junit-and-promotion-outcomes) for how each result affects the test and baseline promotion.

### Contract categories

SpanCase should distinguish:

**Behavioural invariants:** Rules that must hold regardless of the exact execution trajectory.

**Baseline expectations:** Observed behaviour used to identify changes between approved executions.

Behavioural invariants can be passed or failed deterministically.

Baseline differences must be reported separately and should not automatically be classified as violations.

## 5.4 Behavioural comparison

The Comparison Engine evaluates a new execution against an approved baseline.

Initial comparison categories:

| Category | Example |
|---|---|
| Added invocation | An additional tool was called. |
| Missing invocation | An expected tool was not called. |
| Invocation order | Two tool invocations changed order. |
| Argument drift | A tool received different arguments. |
| Model request drift | Prompt, tool definition or model configuration changed. |
| Output structure | Structured response fields changed. |
| Execution budget | Invocation count or duration increased. |
| Execution outcome | A previously successful operation failed. |

The comparison engine must avoid treating irrelevant volatile metadata as semantic changes.

Generated identifiers, wall-clock timestamps, request IDs and other configured volatile fields should not influence semantic comparison.

Textual model output may be retained as recorded data, but raw string matching must not be treated as the primary measure of behavioural correctness.

### Live execution variability

A single live execution does not necessarily establish that a behavioural change is consistent.

The architecture should support scenario-based evaluations involving multiple executions.

Each execution must be evaluated independently against its contracts.

Aggregate reporting may subsequently identify:

- Consistent behavioural changes.
- Intermittent tool-selection changes.
- Variable invocation counts.
- Inconsistent contract outcomes.

Multiple-run aggregation is a future enhancement and is not required for the initial release.

## 5.5 Baseline management

An approved baseline represents a known execution against which future executions may be compared.

SpanCase must distinguish between recording a candidate and promoting an approved baseline.

Initial operations:

| Operation | Purpose |
|---|---|
| `record` | Execute live and create a recording candidate. |
| `replay` | Reproduce an existing recording. |
| `verify` | Execute live and evaluate contracts. |
| `diff` | Execute live and compare against an approved baseline. |
| `update` | Explicitly promote an accepted candidate to baseline. |

Baseline promotion must never happen implicitly.

A developer must explicitly request an update through the supported Java, JUnit or Maven integration. During `update`, SpanCase re-evaluates every configured contract against the immutable candidate event stream; it does not rely on prior verification status. Every configured contract must return `PASSED`. `NOT_EVALUATED`, `SKIPPED` or `FAILED` blocks promotion. If no contracts are configured, the explicit update action is the approval.

After validating the bundle and evaluating contracts, `update` stages a sibling pointer containing the recording ID, schema version, contract-set fingerprint and fresh passing results. Under the scenario publication lock, it atomically installs or replaces `baseline.json`. If the filesystem provider cannot guarantee the required operation, fail with `BASELINE_ATOMIC_MOVE_UNSUPPORTED` and preserve the existing baseline. Never delete the previous pointer first.

The resulting baseline change should be reviewable as a normal source-control change.

Missing recordings or baselines must produce explicit failures with actionable instructions.

Automatic record-if-missing behaviour is excluded from the initial release.

### Suggested recording structure

```text
src/test/resources/spancase/
    customer-support/
        scenario.json
        baseline.json
        recordings/
            <recording-id>/
                manifest.json
                events.jsonl
                payloads/       # optional
```

`baseline.json` points to an immutable recording bundle. Candidate recordings are written under `recordings/<recording-id>/`; the approved baseline pointer changes only through explicit promotion. The final directory convention may be configurable.

## 5.6 Recording format

Recordings must use a portable, versioned JSONL-based event format.

A recording should contain:

- A manifest describing the scenario, execution, producer, schema version, capture completeness, event count and mandatory event-stream integrity digest.
- An ordered stream of execution events.
- Optional external payload files, referenced relative to the bundle and protected by integrity digests.

When storing request fingerprints, include `matching.canonicalisationVersion`, `matching.normalisationProfile` and `matching.normalisationVersion` in the manifest. Increment the relevant version whenever the effective rules or parameters change.

Write `events.jsonl` as UTF-8 without a BOM. Terminate each JSON event, including the last, with exactly one LF byte (`0x0A`). An empty stream has zero bytes. Reject malformed encoding, a BOM, raw carriage returns, blank lines and unterminated events.

The manifest must contain `eventCount` and `eventsSha256`. Verify the event count and the lowercase hexadecimal SHA-256 digest of the exact persisted stream bytes, including all LF delimiters. Readers must hash the raw bytes without reserialising JSON or normalising line endings. This detects changes relative to the manifest. External payloads under `payloads/` retain their exact stored bytes for SHA-256 verification.

The manifest is the seal for a complete recording bundle and is written after the event stream and payload files. Readers must reject unsupported major schema versions and unknown required features; they may ignore unknown optional fields within a supported major version. Loading a recording must not silently migrate or mutate it.

Recording integrity, agent execution outcome and contract verification are separate. A fully captured execution that failed can still be a valid candidate; promotion requires a valid, compatible bundle and passing configured contracts. Without configured contracts, promotion still requires an explicit developer action.

Replay validates required fields across all recorded attempts before invoking any model or tool. Reconstruction fails if any required field is unavailable. Diff compares available fields and reports gaps separately, without inferring equality for a partially captured object.

All SpanCase writers must follow the [ADR-004 publication lock protocol](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md#publication-lock). A mutex within the JVM and an exclusive file lock across processes serialise publication for each scenario. This guarantee requires cooperating writers.

`record` stages, seals and validates the complete bundle in a temporary sibling directory. Hold both locks across the destination check and the atomic directory move on the same filesystem. Any existing entry at `recordings/<recording-id>` causes `RECORDING_ID_COLLISION`. If locking fails, absence cannot be established or atomic publication is unsupported, abort without changing the destination.

Each event should support:

- Schema version inherited from the manifest.
- Scenario identifier.
- Execution identifier.
- Event identifier.
- Sequence number.
- Logical invocation identifier.
- Parent invocation identifier.
- Event type.
- Timestamp and duration, where applicable.
- Trace and span identifiers, where available.
- Operation name.
- Model or tool metadata.
- Request and response payload references.
- Availability of payloads and their fields (`CAPTURED`, `REDACTED`, `OMITTED` or derived `PARTIAL`) and safe reasons for unavailable values.
- Execution outcome.
- Provenance.

### Source-control friendliness

Recordings should be readable and reviewable in Git pull requests.

Requirements:

- Canonical JSON property ordering.
- Keep JSONL checkouts at LF and disable Git text conversion for external payloads, including nested JSONL payloads. See the repository's [.gitattributes](.gitattributes) for the default layout.
- Stable identifiers where practical.
- Deterministic event serialization.
- Semantic comparison independent of volatile timestamps.
- Explicit redaction of sensitive content.
- Structured tool arguments and results wherever practical.

The recording schema must support version evolution without silently interpreting incompatible recordings.

### Provenance and verification status

Event provenance must be represented independently of test verification.

Initial event origins:

| Origin | Meaning |
|---|---|
| `LIVE` | Captured from an actual execution. |
| `RECORDED` | Supplied from an existing recording. |
| `STUBBED` | Supplied through a configured fake or stub. |

Contract evaluation results must be maintained separately:

| Verification result | Meaning |
|---|---|
| `NOT_EVALUATED` | No evaluation occurred. Distinguish missing required evidence from the absence of an applicable contract. |
| `PASSED` | The relevant contract passed. |
| `FAILED` | The relevant contract failed. |
| `SKIPPED` | Evaluation was intentionally skipped. |

A recorded event must never automatically imply a successful verification result.

---

# 6. Technical architecture

SpanCase must use modular components with clearly defined responsibilities.

The core must not contain framework-specific dependencies.

## 6.1 Initial implementation modules

### `spancase-core`

Responsible for:

- Execution event model.
- Recording abstractions.
- Recording persistence.
- Request matching.
- Replay engine.
- Behavioural contracts.
- Comparison engine.
- Baseline management.
- Configuration and execution strategy abstractions.

### `spancase-langchain4j`

Responsible for integrating SpanCase with LangChain4j.

Initial integration points:

- Chat model interactions.
- Tool execution.
- Model response capture.
- Tool request and result capture.
- Replay substitution.

Framework-specific behaviour must remain isolated within this adapter.

### `spancase-junit-jupiter`

Responsible for:

- JUnit 5 extension.
- Scenario lifecycle.
- Recording and replay configuration.
- Contract evaluation.
- Baseline selection.
- Test reporting.
- Failure diagnostics.

## 6.2 Deferred integrations

The architecture should accommodate future modules:

- `spancase-otel`: OpenTelemetry integration.
- `spancase-spring-ai`: Spring AI adapter.
- `spancase-cli`: Standalone command-line interface.
- `spancase-quarkus`: Quarkus-specific integration.

These modules are not required for the initial release.

## 6.3 Proposed high-level architecture

```text
                Java Agent Application
                         |
                         v
                Framework Integration
                  (LangChain4j)
                         |
                         v
                 SpanCase Core API
                         |
             +-----------+-----------+
             |           |           |
             v           v           v
          Recorder    Replay     Contract
                       Engine     Engine
             |           |           |
             v           v           |
           Recording Store           |
             |                       |
             +-----------+-----------+
                         |
                         v
                  Comparison Engine
                         |
                         v
                   JUnit 5 API
                         |
                         v
                  Maven / CI Pipeline
```

The architecture must allow additional agent framework adapters without changing the core recording, replay or contract model.

---

# 7. Technology choices

| Area | Initial choice |
|---|---|
| Language | Java 21+ |
| Build | Maven |
| Testing integration | JUnit 5 |
| Initial agent integration | LangChain4j |
| Application reference | Plain Java, with Quarkus example deferred |
| Serialization | Jackson |
| Recording format | JSONL |
| Contract evaluation | Native Java assertion API |
| Schema validation | JSON Schema-compatible implementation |
| CI/CD | GitHub Actions |
| Integration testing | Testcontainers where appropriate |

Technology choices should remain replaceable behind well-defined interfaces where practical.

## 7.1 Framework neutrality

Although LangChain4j is the first supported integration, the core abstractions must not reflect LangChain4j-specific concepts.

During initial architecture validation, a small compatibility spike against Spring AI must test whether the proposed model and tool interception abstractions can accommodate another Java agent framework.

A full Spring AI adapter is deferred.

---

# 8. Observability and OpenTelemetry

OpenTelemetry is an optional interoperability integration, not a required product foundation.

SpanCase maintains an independent internal event model and recording format. Its core testing capabilities must operate without an OpenTelemetry SDK, collector or observability backend.

Where OpenTelemetry is available, SpanCase may use trace and span identifiers to correlate agent execution events with distributed traces and expose relevant testing diagnostics through existing observability infrastructure.

OpenTelemetry instrumentation must not be required for authoritative execution capture, replay substitution or behavioural contract evaluation. Framework-level interception remains responsible for capturing and controlling model and tool interactions.

Future OpenTelemetry integration should support:

- Correlation between agent execution events and distributed traces.
- Preservation of trace and span identifiers.
- Compatible GenAI and tool execution metadata.
- Integration with existing observability backends.
- Export of diagnostic information without exposing sensitive payloads.

A future `SpanProcessor` integration may allow SpanCase to consume sufficiently detailed GenAI spans from additional frameworks.

However, framework-level interception remains necessary for reliable replay because a trace processor does not inherently provide a mechanism to replace model responses or tool results.

OpenTelemetry instrumentation must never be a prerequisite for basic recording, replay or contract evaluation.

---

# 9. Security and privacy

Recordings may contain confidential prompts, customer information, business data and credentials.

Security must be treated as a core design concern.

SpanCase must:

1. Never persist API credentials or authentication headers.
2. Provide explicit payload capture controls.
3. Support configurable redaction rules.
4. Redact common secret patterns before persistence.
5. Avoid exporting prompt and completion payloads through OpenTelemetry by default.
6. Support atomic recording writes.
7. Clearly document the risk of committing sensitive recordings to source control.
8. Allow recording metadata to be retained without sensitive payload content.
9. Fail explicitly when replay requires payloads that were not captured.
10. Never silently execute live tools as a fallback for missing replay interactions.

## 9.1 Capture and redaction

By default, retain safe execution metadata only. Allow each scenario to opt into model requests, responses, tool arguments, results, structured failures and final outputs independently. Disclose enabled categories and replay limitations before execution. Use synthetic inputs for shareable fixtures.

Select permitted data in memory, exclude credentials and authentication headers, then apply mandatory secret detection and scenario rules to every copy, including nested message history. Only then may SpanCase canonicalise permitted inputs, fingerprint complete requests and write sanitised data, including temporary files. Bundle integrity digests cover the final stored bytes. A policy error aborts capture with `CAPTURE_POLICY_ERROR` and prevents publication.

Protect JSON member names as well as values. Withhold sensitive map entries without exposing keys in payloads, availability metadata, field paths or diagnostics.

## 9.2 Using protected recordings

Apply the [ADR-007 availability rules](docs/ADR/ADR-007-privacy-and-redaction.md#availability) before replay. Derive `PARTIAL` for a retained object or array with any withheld descendant. A captured JSON null remains `CAPTURED`. Contracts may use complete sibling fields. A contract requiring unavailable data returns `NOT_EVALUATED` and blocks promotion. Never substitute redaction markers or fill gaps through live calls.

Restrict diagnostics, JUnit reports and telemetry to safe identifiers, reason codes and corrective guidance. Never expose suppressed values, their hashes or raw exception text. Redaction can miss unfamiliar secrets and personal or business data. Review all recording files and external payloads before committing them.

The framework does not claim to provide complete isolation of arbitrary network, filesystem or operating-system side effects.

Its guarantees apply to interactions intercepted through supported integration boundaries.

---

# 10. Scope and non-goals

## 10.1 Initial release scope

The initial release focuses on:

- Core event and recording model.
- LangChain4j integration.
- JUnit 5 integration.
- Recording and deterministic replay.
- Independent model and tool execution strategies.
- Deterministic behavioural contracts.
- Basic behavioural comparison.
- Explicit baseline management.
- Source-control-friendly recordings.
- Automated tests and runnable examples.

The objective is to deliver a usable testing framework before introducing additional infrastructure.

## 10.2 Explicit non-goals

The initial release will not attempt to:

- Build or host AI agents.
- Replace LangChain4j or Spring AI.
- Provide a hosted observability platform.
- Replace OpenTelemetry.
- Provide a general-purpose LLM evaluation platform.
- Use an LLM judge for contract evaluation.
- Intercept arbitrary operating-system or network activity.
- Provide general-purpose execution sandboxes.
- Guarantee identical behaviour across model versions.
- Provide a graphical testing dashboard.
- Implement automatic baseline updates.
- Support arbitrary streaming or multi-agent execution.
- Provide advanced parallel replay guarantees.

## 10.3 Execution limitations

Initial supported execution:

- Single-agent workflows.
- Sequential model and tool interactions.
- Non-streaming model responses.
- Explicitly instrumented model and tool boundaries.

Streaming, asynchronous parallel interactions and multi-agent workflows are deferred.

The event model should nevertheless reserve the capability to represent invocation lifecycle events and parent-child execution relationships.

---

# 11. Acceptance criteria

The initial release must satisfy the following acceptance criteria.

| ID | Requirement |
|---|---|
| AC-01 | A LangChain4j agent execution can be recorded into a versioned fixture. |
| AC-02 | The recorded execution can be replayed without model-provider credentials or external tool access. |
| AC-03 | Material changes to tool identity or arguments are detected during replay. |
| AC-04 | Model-request drift is detected and handled according to configurable policies. |
| AC-05 | Developers can define reusable behavioural invariants using JUnit 5. |
| AC-06 | Live model execution can be evaluated against deterministic contracts using controlled tools. |
| AC-07 | New live executions can be compared against approved baselines. |
| AC-08 | Behavioural differences are reported by category rather than only as raw JSON differences. |
| AC-09 | Baseline updates require explicit developer approval. |
| AC-10 | Unexpected tool calls during replay cannot silently execute real implementations. |
| AC-11 | Recording contents are versioned, redacted and suitable for source-control review. |
| AC-12 | The reference example demonstrates recording, offline replay, live verification and behavioural comparison. |

Passing unit tests alone does not establish acceptance.

The repository must include executable demonstrations of these capabilities.

---

# 12. Development roadmap

## Milestone 0 — Architecture validation

Establish the fundamental design decisions.

Deliverables:

- Event model proposal.
- Recording format proposal.
- Request matching rules.
- Model and tool interception boundaries.
- Baseline lifecycle.
- Framework neutrality validation against LangChain4j and a small Spring AI feasibility spike.

Exit condition:

The core abstractions and interaction semantics are sufficiently defined to begin implementation.

## Milestone 1 — Core recording and replay

Deliverables:

- Core event model.
- Recording persistence.
- Model interaction capture.
- Tool interaction capture.
- Request matching.
- Model-request drift detection.
- Replay engine.
- Strict failure handling.
- Versioned recording fixtures.

Exit condition:

A simple LangChain4j agent can be recorded and replayed entirely offline, with no live model or external tool invocations.

## Milestone 2 — Contracts and JUnit

Deliverables:

- JUnit 5 extension.
- Contract definition API.
- Invocation assertions.
- Ordering assertions.
- Argument validation.
- Invocation budgets.
- Execution reporting.

Exit condition:

Developers can execute repeatable tests and receive actionable contract failure reports.

## Milestone 3 — Live verification and behavioural diff

Deliverables:

- Live model execution.
- Configurable tool stubs.
- Behavioural comparison.
- Model-request drift reporting.
- Tool-selection and argument comparisons.
- Baseline candidate management.
- Explicit baseline promotion.

Exit condition:

A modified prompt or model can be evaluated against a controlled scenario, with meaningful differences reported and contracts evaluated independently.

## Milestone 4 — Developer experience and first release

Deliverables:

- Comprehensive quick-start documentation.
- Reference Java agent application.
- GitHub Actions integration example.
- Architecture documentation.
- Security documentation.
- Benchmark methodology.
- First versioned public release.

Exit condition:

An external Java developer can integrate SpanCase into a supported application, record an execution, execute regression tests and inspect behavioural differences.

---

# 13. Architecture Decision Records

The following ADRs govern the architectural decisions planned for Milestone 0. Their status is noted individually; accepted decisions are linked here.

### ADR-001: Execution event model and recording format

**Status: Accepted.** See [ADR-001](docs/ADR/ADR-001-execution-event-model.md).

The decision defines the event kinds, invocation relationships, payload availability, canonical JSON and compatibility rules. [ADR-004](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md) governs the recording lifecycle.

### ADR-002: Request identity, matching and drift policies

**Status: Accepted.** See [ADR-002](docs/ADR/ADR-002-request-identity-and-replay-matching.md).

The decision establishes:

- Logical interaction address structure and repeated-operation identity policies.
- Model and tool matching, including request fingerprint drift handling.
- Retry visibility and attempt selection at the interception boundary.
- Fail-closed replay behavior and deterministic diagnostics.

### ADR-003: Model and tool interception boundaries

Determine:

- Model wrapper abstractions.
- Tool invocation interception.
- Independent execution strategies.
- Safe replay substitution.
- Integration boundaries for agent frameworks.

### ADR-004: Recording lifecycle and baseline promotion

**Status: Accepted.** See [ADR-004](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md).

The decision establishes:

- Immutable recording bundles with a manifest, JSONL events and optional referenced payloads.
- Schema compatibility and explicit migration rules.
- Atomic candidate sealing and baseline-pointer promotion.
- Replay behavior for incomplete, redacted or incompatible data.
- Separation of recording integrity, execution outcome and verification status.

### ADR-005: Framework-neutral integration architecture

Determine:

- Core extension interfaces.
- LangChain4j adapter responsibilities.
- Spring AI compatibility requirements.
- Separation of testing semantics from framework-specific APIs.

### ADR-007: Privacy and redaction

**Status: Accepted.** See [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md).

The decision defines capture defaults, the order of redaction and fingerprinting, safe diagnostics and the evidence required for matching, replay, comparison and promotion.

Each ADR must document the problem, alternatives considered, decision, consequences and validation evidence.

---

# 14. Project success measures

SpanCase should be evaluated through practical engineering outcomes.

- A Java developer can instrument a supported agent with minimal application changes.
- Recordings are portable, versioned and reviewable.
- Replay works without external dependencies.
- Behavioural contracts are deterministic and reusable.
- Prompt and model changes can be evaluated through live executions.
- Behavioural differences are presented meaningfully.
- Unexpected tool calls cannot silently execute real implementations.
- The framework integrates naturally into existing Maven/JUnit workflows.
- Additional framework adapters can be implemented without modifying the core testing semantics.

## 14.1 Guiding engineering principles

**Determinism where possible.** Replay and contract evaluation must produce repeatable results.

**Explicitness over magic.** Recording, replay, external execution and baseline promotion must be intentional and visible.

**Observable behaviour over assumed reasoning.** Test actual interactions, decisions and side effects rather than attempting to validate hidden model reasoning.

**Framework independence.** Agent frameworks are integration targets, not architectural dependencies of the core.

**Practical security.** Sensitive data capture and external tool execution must be controlled explicitly.

**Incremental delivery.** Deliver a useful testing framework before expanding into a general-purpose agent engineering platform.

---

# 15. Project summary

SpanCase aims to make AI-agent testing a practical part of everyday Java engineering.

By combining deterministic replay, executable behavioural contracts and baseline-based regression analysis, it provides engineering teams with a way to assess agent behaviour beyond conventional application testing.

Its initial focus is the Java ecosystem, with LangChain4j as the first integration and a framework-neutral core designed for future expansion.

**SpanCase: Agent Testing for Java.**

Record. Replay. Verify.
