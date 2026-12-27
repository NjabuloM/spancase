# SpanCase architecture

The [customer example](../examples/customer-lookup/README.md) shows where SpanCase fits into a plain Java application. The application supplies its model and tool interfaces. The test supplies the implementations at those boundaries.

```mermaid
flowchart TD
    Test["Java test or JUnit extension"] --> Plan["InteractionPlan and RecordingStore"]
    Test --> Agent["Application and LangChain4j AI Service"]
    Agent --> Adapter["Decorated ChatModel and ToolExecutor"]
    Adapter --> Live["Configured model and tool delegates"]
    Adapter --> Replay["ReplaySession"]
    Plan --> Replay
    Plan --> Adapter
    Adapter --> Events["Policy-filtered events"]
    Events --> Rules["Contract results"]
    Events --> Diff["Behavioural differences and evidence gaps"]
    Events -->|Explicit record| Candidate["Immutable candidate"]
    Candidate -->|Explicit update with contract checks| Pointer["baseline.json"]
    Pointer -->|Select recording| Replay
    Pointer -->|Select recording| Diff
```

## Module boundaries

| Module | Responsibilities |
|---|---|
| [Core](../spancase-core/src/main/java/dev/spancase/core) | Framework-neutral events, capture policy, recording validation and publication, replay matching, contracts and comparison. |
| [LangChain4j](../spancase-langchain4j/src/main/java/dev/spancase/langchain4j) | Decorate the model and tool, assign logical operations, capture supported request settings and reconstruct recorded responses. |
| [JUnit Jupiter](../spancase-junit-jupiter/src/main/java/dev/spancase/junit/jupiter) | Bind a fresh adapter per test, inject the scenario, finish after successful execution and report changes separately from contract violations. |
| [Customer example](../examples/customer-lookup) | A Maven consumer of the public APIs. The agent depends on LangChain4j. Its test code owns capture, replay, verification, comparison and approval. |

The two integrations depend on core. Core has no runtime dependency on JUnit, LangChain4j or a telemetry backend. [Optional trace IDs](ADR/ADR-006-opentelemetry-positioning.md) support correlation. Execution events remain the source of evidence.

## Follow an interaction

1. **Bind.** A scenario has a stable name. Each run has its own execution ID. Configure the model and tool [strategies](interaction-strategies.md) independently. Validate required delegates and resolve the selected recording before invoking the application.
2. **Observe.** A model request or tool call opens an attempt. A response, result or error closes it. A tool call references its parent model invocation. Explicit retries share an invocation ID and increment the attempt. Only an application submission creates a final output event.
3. **Identify.** Match by parent, operation and occurrence within the scenario. Use stable occurrence keys for repetitions that can diverge. Positional identity requires invariant order and count. Generated IDs correlate events within a run. Request fingerprints measure drift after identity selection.
4. **Finish.** Completion checks catch unfinished work, denied interactions and unconsumed replay attempts. Live verification and comparison own completion. A diagnostic snapshot can miss subsequent calls. In JUnit, let the extension finish its managed run.
5. **Evaluate.** [Contracts](behavioral-contracts.md) express invariants independently of the execution source. [Diff](behavioral-diff.md) describes observed differences and missing evidence against a pinned baseline. A changed prompt can satisfy every rule.

## Storage and approval

[Record](recording-storage.md) publishes a new immutable bundle with a manifest, ordered events and optional external payloads. Readers validate integrity and apply current privacy rules. Replay reconstructs only supported, complete evidence. A changed tool name or mismatched arguments stop substitution. Model request drift has a [separate policy](request-matching.md).

Only an explicit [update](junit-scenarios.md#approve-a-baseline) publishes the baseline pointer. The store evaluates the supplied rules again against the sealed candidate. Every rule must pass. With no rules, the explicit call is itself approval. A scenario lock coordinates publishers and atomic replacement preserves the prior pointer on unsupported filesystems.

## Supported scope

Use JDK 21 or newer, Maven, JUnit 5 and the supported LangChain4j integration. Use one agent per scenario, one owning thread, sequential calls and synchronous non-streaming model responses. Instrument every boundary you intend to control. For model-specific settings outside the supported input profile, expect incomplete evidence. See [capture coverage](langchain4j-capture.md) and the [security guide](security.md).

Streaming, asynchronous or parallel interactions, multi-agent orchestration and a production Spring AI adapter are deferred. Replay re-executes Java orchestration with prior model decisions. It cannot predict decisions from a new prompt. A single live run supplies one trajectory. SpanCase does not aggregate model quality or use a model to judge contracts.
