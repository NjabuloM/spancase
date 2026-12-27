# SpanCase Backlog

Stories are ordered by dependency. Complete the architecture and boundary decisions before committing to the recording schema; later stories build on the earlier capabilities. “Done” means the acceptance criteria below are met and the outcome is demonstrated in the repository.

## Epic 1: Validate the design

### SPAN-1 — Resolve product positioning

As a project maintainer, I want the README and specification to describe the same product so that contributors and adopters do not build toward conflicting expectations.

**Acceptance criteria**

- Decide whether OpenTelemetry is a required product foundation or a future interoperability integration.
- Align the README tagline with the decision and Sections 1 and 8 of the specification.
- Record the decision and its consequences.

### SPAN-2 — Prove the framework interception boundaries

**Status: Complete.** See [`spikes/framework-interception/RESULTS.md`](spikes/framework-interception/RESULTS.md).

As an implementer, I want a small LangChain4j and Spring AI feasibility spike so that core abstractions are based on real interception points.

**Acceptance criteria**

- [x] Demonstrate capture and substitution of one non-streaming model interaction and one tool interaction in LangChain4j.
- [x] Document whether framework-generated tool-call IDs or other runtime IDs must be translated during replay.
- [x] Demonstrate that the proposed core boundary can be represented by a small Spring AI spike, or document the incompatibility and revise the neutrality claim.
- [x] Keep the spike disposable; no full second adapter is required.

### SPAN-3 — Define event identity and divergent replay behavior

**Status: Complete.** See [`docs/ADR/ADR-002-request-identity-and-replay-matching.md`](docs/ADR/ADR-002-request-identity-and-replay-matching.md).

As a SpanCase user, I want replay to match recorded interactions predictably even when execution diverges, so that a changed decision cannot consume an unrelated recorded response.

**Acceptance criteria**

- [x] Specify how logical invocation IDs are assigned and propagated across model requests, tool calls, retries and failures.
- [x] Specify behavior when a recorded invocation is skipped, repeated, reordered, or requested with a changed tool call ID.
- [x] Specify deterministic failure diagnostics for ambiguous or unmatched interactions.
- [x] Keep request fingerprints as drift evidence, not sole identity, as required by the specification.

### SPAN-4 — Define the recording and baseline lifecycle

**Status: Complete.** See [`docs/ADR/ADR-004-recording-and-baseline-lifecycle.md`](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md).

As a maintainer, I want an explicit recording lifecycle so that partial writes and unreviewed data cannot become approved fixtures.

**Acceptance criteria**

- [x] Define manifest, event, payload-reference and schema-version compatibility rules.
- [x] Define atomic candidate creation, validation, and explicit promotion behavior.
- [x] Define handling of incompatible schema versions and incomplete/redacted payloads.
- [x] Record ADR-004 with alternatives, consequences and validation evidence. Other ADR decisions remain with their respective architecture stories.

### SPAN-5 — Specify privacy and redaction semantics

**Status: Complete.** See [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md).

As a developer, I want to understand how redaction affects recording and replay so that sensitive data is not accidentally persisted and fixtures remain usable.

**Acceptance criteria**

- [x] Define the order of capture, redaction, fingerprinting, persistence and comparison.
- [x] Define how redacted or omitted fields affect matching and which replay operations become unavailable.
- [x] Define safe defaults for payload capture and common secret handling, including failure/reporting behavior.
- [x] Document that redaction rules cannot guarantee discovery of every sensitive value.

## Epic 2: Establish the Java project and core model

### SPAN-6 — Create the Maven module skeleton

**Status: Complete.** See the [build instructions](README.md#build) and [parent POM](pom.xml).

As a Java developer, I want the project to build as the planned modules so that core and adapters can evolve independently.

**Depends on:** SPAN-1, SPAN-2

**Acceptance criteria**

- [x] Create a Maven parent and `spancase-core`, `spancase-langchain4j`, and `spancase-junit-jupiter` modules.
- [x] Set Java 21 as the minimum and keep framework dependencies out of core.
- [x] Establish license, formatting, and CI build conventions.

### SPAN-7 — Implement the versioned execution event model

**Status: Complete.** See the [event format](docs/ADR/ADR-001-execution-event-model.md) and [codec tests](spancase-core/src/test/java/dev/spancase/core/event/EventJsonTest.java).

As an adapter author, I want framework-neutral event types so that recorded executions have consistent semantics.

**Depends on:** SPAN-3, SPAN-4, SPAN-5

**Acceptance criteria**

- [x] Represent scenario/execution IDs, stable event IDs, sequence, logical and parent invocation IDs, event kind, operation, outcome and provenance.
- [x] Represent model requests/responses, tool calls/results/errors, timing and optional trace/span IDs.
- [x] Keep provenance separate from contract verification status.
- [x] Derive `PARTIAL` recursively from child availability and withheld map entries as defined in [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md#availability). Preserve captured JSON nulls and array positions.
- [x] Define canonical JSON serialization and schema compatibility behavior.

### SPAN-8 — Implement recording storage and validation

**Status: Complete.** See the [storage guide and validation evidence](docs/recording-storage.md).

As a developer, I want recordings to be portable and reviewable so that fixtures can be safely committed and replayed.

**Depends on:** SPAN-5, SPAN-7

**Acceptance criteria**

- [x] Stage the manifest, JSONL stream and optional payloads in a temporary sibling directory. Validate the complete bundle before publishing it in one atomic directory move.
- [x] Follow the [ADR-004 publication lock protocol](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md#publication-lock). Hold the JVM mutex and exclusive file lock across the destination check and move. Fail safely if locking or atomic publication is unavailable.
- [x] Demonstrate that concurrent publishers using the same ID, both within one JVM and across JVMs, produce one intact candidate. The losing publisher reports `RECORDING_ID_COLLISION`.
- [x] Write `events.jsonl` as UTF-8 without a BOM and with one LF after every event, including the last. Validate the encoding, delimiters, event count and SHA-256 of the exact stored bytes. Demonstrate stable event and payload digests across Git checkouts with and without automatic CRLF conversion.
- [x] Support optional external payload references. Default to metadata only and apply mandatory and scenario redaction rules to selected payloads and embedded copies before fingerprinting or staging. Abort publication on policy errors.
- [x] Protect sensitive map keys in payloads, metadata and diagnostics. Include [matching identifiers](docs/ADR/ADR-007-privacy-and-redaction.md#matching-compatibility) in the manifest whenever the recording contains request fingerprints.
- [x] Reject incomplete recordings from baseline promotion and report missing required payloads.
- [x] Ensure serialization is stable and errors identify the scenario and event.

Use `RecordingException.code()` to distinguish invalid data, exceeded limits and unsupported schemas.

## Epic 3: Record and replay agent behavior

### SPAN-9 — Capture LangChain4j model and tool interactions

**Status: Complete.** See the [capture guide and reference fixture](docs/langchain4j-capture.md).

As an agent developer, I want to record supported agent interactions without changing application behavior so that I can create replay fixtures.

**Depends on:** SPAN-6, SPAN-7, SPAN-8

**Acceptance criteria**

- [x] Capture non-streaming model requests/responses and tool invocation arguments/results/failures.
- [x] Preserve logical identity and parent-child relationships established in SPAN-3.
- [x] Mark live, recorded and stubbed event origins accurately.
- [x] Demonstrate a fixture with the reference agent.

### SPAN-10 — Match requests and report drift

**Status: Complete.** See the [request matching and drift guide](docs/request-matching.md).

As a developer, I want logical matching and explicit drift reports so that changed requests are visible without accidentally selecting the wrong response.

**Depends on:** SPAN-9

**Acceptance criteria**

- [x] Canonicalize model requests and tool arguments according to documented rules.
- [x] Define which provider and model identifiers, messages, tool definitions, sampling parameters and other model settings contribute to the fingerprint. Version the matching identifiers when changing the current payload-only profile.
- [x] Decide whether fingerprints represent explicit request settings or effective settings after model defaults are applied. Test changes to supported defaults, including sampling settings and tool definitions. If effective settings cannot be determined reliably, report the comparison as unavailable.
- [x] Check current privacy restrictions before reusing a fingerprint. If matching identifiers differ or are missing, recompute both fingerprints under the same current rules when complete permitted inputs exist. Otherwise apply the unavailable drift policy.
- [x] Match model interactions by logical identity and report request fingerprint differences under IGNORE/WARN/FAIL policies (WARN by default).
- [x] Distinguish unavailable request comparisons from observed drift. Apply the [Section 5.2 drift policies](SPECIFICATION.md#model-drift-policies) without fingerprinting withheld values.
- [x] Require logical identity, tool name and canonical arguments for tool replay. Reject `PARTIAL` arguments before normalisation and report material mismatches separately.
- [x] Apply only explicitly configured normalization rules.

### SPAN-11 — Implement safe deterministic replay

**Status: Complete.** See the [offline replay guide and reference test](docs/deterministic-replay.md).

As a developer, I want to replay a fixture without external access so that application logic can be tested offline.

**Depends on:** SPAN-10

**Acceptance criteria**

- [x] Supply recorded model responses and tool results for supported sequential, non-streaming flows.
- [x] Fail clearly on missing, ambiguous, incompatible or mismatched interactions.
- [x] Check required tool arguments, responses, results and all grouped retry outcomes before replay. Fail on withheld required data before consuming an outcome or invoking a live delegate, even when a later retry succeeded.
- [x] Never fall back to a live model or real tool in replay.
- [x] Demonstrate replay without provider credentials or external tool access.

## Epic 4: Contracts and JUnit workflow

### SPAN-12 — Define reusable behavioral contracts

**Status: Complete.** See the [contract API and customer lookup example](docs/behavioral-contracts.md).

As a test author, I want deterministic assertions over execution events so that agent behavior can be checked independent of execution mode.

**Depends on:** SPAN-7

**Acceptance criteria**

- [x] Support required/prohibited invocation, invocation counts, ordering, allowlists and execution budgets.
- [x] Support argument and structured output JSON Schema validation.
- [x] Report each failure with the violated rule and relevant event.
- [x] Evaluate contracts on available fields of a `PARTIAL` object. Return `NOT_EVALUATED` when required evidence is unavailable, even if the live contract passed.
- [x] Keep baseline differences distinct from invariant failures. No LLM judge is used.

### SPAN-13 — Integrate scenarios with JUnit 5

**Status: Complete.** See the [JUnit 5 scenarios and baseline approval guide](docs/junit-scenarios.md).

As a Java test author, I want a JUnit extension for scenario setup and reporting so that SpanCase fits normal Maven test workflows.

**Depends on:** SPAN-8, SPAN-11, SPAN-12

**Acceptance criteria**

- [x] Configure scenario, mode, fixture/baseline and interaction strategies through a documented Java API.
- [x] Produce actionable test failures for missing fixtures, replay mismatches and contract violations.
- [x] By default, fail JUnit with `CONTRACT_EVIDENCE_UNAVAILABLE` if any configured, applicable contract lacks required evidence. Preserve its `NOT_EVALUATED` result even when other contracts pass. Report intentional skips according to configuration.
- [x] Disclose effective capture settings and replay limitations. Keep raw payloads, suppressed values and source exception text out of JUnit diagnostics.
- [x] Support record as candidate creation and require an explicit update action for promotion. During update, re-evaluate configured contracts against the immutable candidate events and reject `NOT_EVALUATED`, `SKIPPED` or `FAILED`; when no contracts are configured, require explicit developer approval.
- [x] Publish `baseline.json` under the same scenario lock. Demonstrate atomic first installation and replacement, and that unsupported replacement leaves the previous pointer unchanged.
- [x] Ensure missing recordings never trigger automatic record-if-missing behavior.

## Epic 5: Live verification and behavioral comparison

### SPAN-14 — Configure independent model and tool strategies

**Status: Complete.** See the [strategy guide and eight-combination example](docs/interaction-strategies.md).

As a test author, I want model and tool strategies configured independently so that live-model tests can use controlled tools.

**Depends on:** SPAN-9, SPAN-13

**Acceptance criteria**

- [x] Support LIVE and RECORDED model strategies and LIVE, RECORDED, STUBBED and DENY tool strategies.
- [x] Require explicit configuration for real tool execution.
- [x] Verify strategy combinations and failures are reported before unsafe fallback can occur.

### SPAN-15 — Verify live executions against contracts

**Status: Complete.** See the [live verification guide and read-only customer example](docs/live-verification.md).

As a developer, I want to run a live model with controlled tools and deterministic contracts so that prompt/model changes can be evaluated.

**Depends on:** SPAN-12, SPAN-14

**Acceptance criteria**

- [x] Capture live executions and evaluate contracts independently of model variability.
- [x] Include a demonstration of prohibited tool use and a passing/failing contract outcome.
- [x] Make provider credentials and external execution requirements explicit in test configuration.

### SPAN-16 — Compare executions with approved baselines

**Status: Complete.** See the [behavioural diff and candidate review guide](docs/behavioral-diff.md).

As a developer, I want categorized behavioral diffs so that changes can be reviewed without treating every difference as a failure.

**Depends on:** SPAN-10, SPAN-13, SPAN-15

**Acceptance criteria**

- [x] Report added/missing invocations, order changes, argument/model-request drift, output structure, budgets and outcome changes.
- [x] Ignore configured volatile metadata in semantic comparison.
- [x] Compare available fields of `PARTIAL` objects, retain observed differences and report unavailable fields separately. Never infer complete equality from a subset of fields.
- [x] Keep diff results distinct from contract failures.
- [x] Require explicit promotion of an accepted candidate and show the source-control review path.

## Epic 6: Release readiness

### SPAN-17 — Deliver the end-to-end reference workflow

**Status: Complete.** See the [runnable customer workflow](examples/customer-lookup/README.md), [architecture](docs/architecture.md) and [security guide](docs/security.md).

As an external Java developer, I want a runnable example covering the primary lifecycle so that I can evaluate SpanCase before adoption.

**Depends on:** SPAN-11, SPAN-13, SPAN-15, SPAN-16

**Acceptance criteria**

- [x] Demonstrate record, offline replay, live verification, categorized diff and explicit baseline update.
- [x] Include a quick start, Maven/CI example, architecture and security documentation.
- [x] State supported and deferred execution limits, including sequential/non-streaming scope.
- [x] Provide repository automation that builds the modules and runs the example checks.

### SPAN-18 — Prepare the first versioned release

**Status: Preparation complete.** See the [0.1.0 release notes and compatibility statement](docs/releases/0.1.0.md) and [maintainer checklist](docs/releasing.md). Tagging and publication remain separate release actions.

As a maintainer, I want a release checklist and compatibility statement so that adopters can depend on a clearly scoped version.

**Depends on:** SPAN-17

**Acceptance criteria**

- [x] Publish module coordinates, supported Java/framework versions and schema compatibility policy.
- [x] Document known limitations and migration expectations.
- [x] Complete the Apache-2.0 release metadata and versioned release notes.

## Future work

### SPAN-19 — Compare provider-specific effective requests in LangChain4j

As an agent developer using a supported LangChain4j provider, I want to detect meaningful changes to provider-specific settings after the model applies defaults and request overrides.

**Depends on:** SPAN-10

**Acceptance criteria**

- Publish a compatibility matrix for commonly used providers and their parameter implementations.
- Identify supported settings, unsupported settings and any settings excluded by privacy rules for each provider.
- Test changes to defaults and explicit overrides, including overrides that leave the effective request unchanged.
- Keep comparison unavailable whenever the adapter cannot determine all required settings safely.
- Run provider integration tests without live credentials or external model calls.
- Version the input profile whenever coverage changes and test compatibility with earlier recordings.

## Risks to track

- **Recording size.** The store reads fixtures into memory. Consider configurable limits on total bundle bytes, event count, individual payload bytes and aggregate external payload bytes in a future storage story.

- **Interaction identity under divergent trajectories:** If the agent skips or repeats calls, choosing the “next” recording by sequence can feed the wrong result. Resolve in SPAN-3 before schema and adapter implementation.
- **Framework IDs and replay substitution:** Tool-call IDs may be generated by the model/framework and referenced in follow-up messages. Resolve translation requirements in SPAN-2/SPAN-3.
- **Redaction versus replayability:** Use the [ADR-007 scenarios](docs/ADR/ADR-007-privacy-and-redaction.md#validation-evidence) to check that missing evidence cannot hide drift, establish a tool match or satisfy a contract.
- **Single-run diff confidence.** The [0.1.0 limitations](docs/releases/0.1.0.md#known-limitations) explain that one live trajectory can be noisy. Consider multi-run aggregation after initial adoption.
