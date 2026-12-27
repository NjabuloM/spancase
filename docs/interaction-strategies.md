# Independent model and tool strategies

Choose where model responses and tool results come from for one sequential run. For example, a changed prompt can drive a live model while the lookup tool returns reviewed fixture data. The application still runs its orchestration code.

## Try the eight combinations

From the repository root with JDK 21, run the [strategy tests](../spancase-langchain4j/src/test/java/dev/spancase/langchain4j/LangChain4jScenarioTest.java). They use counting in-process delegates for the `LIVE` paths. No provider credentials or external tool access are needed.

**Linux or macOS**

```bash
./mvnw -pl spancase-langchain4j -am "-Dtest=LangChain4jScenarioTest#dispatchesOnlyToExplicitlySelectedBoundaries" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl spancase-langchain4j -am "-Dtest=LangChain4jScenarioTest#dispatchesOnlyToExplicitlySelectedBoundaries" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Each case checks which delegates ran and which source produced each event. The two `DENY` cases pass only if the attempted tool execution fails and the scenario cannot continue.

## Choose a plan

Import `InteractionPlan`, `InteractionPlan.Model` and `InteractionPlan.Tool` from `dev.spancase.core.recording`. These are the factory calls for each combination.

| Tool strategy | Live model | Recorded model |
|---|---|---|
| Stubbed | `InteractionPlan.live()` | `InteractionPlan.fixture("v1", Model.RECORDED, Tool.STUBBED)` |
| Recorded | `InteractionPlan.fixture("v1", Model.LIVE, Tool.RECORDED)` | `InteractionPlan.fixture("v1", Model.RECORDED, Tool.RECORDED)` |
| Denied | `InteractionPlan.live(Tool.DENY)` | `InteractionPlan.fixture("v1", Model.RECORDED, Tool.DENY)` |
| Live | `InteractionPlan.live(Tool.LIVE)` | `InteractionPlan.fixture("v1", Model.RECORDED, Tool.LIVE)` |

Replace `fixture("v1", ...)` with `baseline(...)` to follow the [approved baseline](junit-scenarios.md#approve-a-baseline). The selection is resolved once per run. A plan without recorded interactions needs no fixture. The existing `SpanCaseExtension.replay` and `replayBaseline` APIs keep both boundaries recorded.

## Wire a JUnit scenario

Use the [JUnit setup](junit-scenarios.md) with a configured `RecordingStore store`, current `Contracts rules` and a provider-backed `ChatModel` factory. In this example `assistant` builds the application service with the supplied decorators. Use the same operation addresses that identified the lookup during recording.

```java
@RegisterExtension
static final SpanCaseExtension scenario = SpanCaseExtension.run(
        store,
        InteractionPlan.fixture("v1", Model.LIVE, Tool.RECORDED),
        rules,
        execution -> LangChain4jScenario.builder(execution)
                .liveModel(createModel())
                .build());

@Test
void findCustomer(LangChain4jScenario run, ScenarioOutput output) {
    var model = run.model(() -> Operation.positional("model-turn"));
    var tool = run.tool(() -> Operation.once("lookup"));
    String answer = assistant(model, tool).answer("Find a customer");
    output.submit(new Payload.Scalar(answer));
}
```

Import `LangChain4jScenario` and `Operation` from `dev.spancase.langchain4j`. See the [executable JUnit tests](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/SpanCaseExtensionTest.java) for a self-contained lookup.

Reuse the `InteractionPlan` and open a fresh execution for each scenario. For a standalone run, create `var execution = plan.open(store, "run-1");` and pass `execution` to the builder. Call `run.finish()` to obtain completed observations or `execution.verify(run, rules)` for [live verification](live-verification.md#verify-a-standalone-run), which finishes the run for you. A second build with that execution fails with `EXECUTION_ALREADY_BOUND`, even from a different builder. JUnit opens a new execution for each invocation and checks the current contracts. Neither path writes a candidate or updates a baseline.

## Bind only the selected delegates

- **Live model** requires `.liveModel(chatModel)`. A real provider can receive prompts and tool results, including data from fixtures. Use approved synthetic data and an isolated test account.
- **Stubbed tool** requires `.stubbedTool((request, memoryId) -> "Customer 42")` or a developer-supplied test executor. Keep side effects out of that executor.
- **Live tool** requires both `Tool.LIVE` and `.liveTool(executor)`. This permits real side effects, even when a recorded model supplied the request. Limit the executor to approved tools and test resources.
- **Recorded boundaries** accept no delegate. SpanCase checks the selected fixture before use. Missing or incompatible data stops execution. A mismatch never switches to another source.
- **Denied tools** accept no delegate. Both executor entry points reject the call with `TOOL_EXECUTION_DENIED`. The run stays invalid if application code catches the error.

The builder rejects missing, duplicate or conflicting delegates with `MODEL_BINDING_MISMATCH` or `TOOL_BINDING_MISMATCH` before returning an executable scenario. Supply one executor that routes the selected tools for the run. SpanCase controls calls through its decorators. Application code and custom adapters remain responsible for their own external calls.

## Replay a provider-backed model

For a `Model.RECORDED` plan, `run.model(operation)` assumes `ModelProvider.OTHER` and empty defaults. If the original client used different settings, supply the expected provider and defaults explicitly. This example uses `dev.langchain4j.model.ModelProvider` and `dev.langchain4j.model.chat.request.ChatRequestParameters`.

```java
var defaults = ChatRequestParameters.builder().temperature(0.3).build();
var model = run.model(ModelProvider.OPEN_AI, defaults,
        () -> Operation.positional("model-turn"));
```

The adapter compares the effective request without constructing a live client. Changes to the provider or effective parameters still trigger the configured drift policy. A live model supplies its own defaults and rejects this overload.

## Matching and evidence

- A live model can make extra turns. Pass the pending request from the current live response to the tool executor. Its call ID can differ from the fixture's ID. Within the live response the ID must identify one pending proposal with the same name and equivalent JSON arguments. Stale or ambiguous requests invalidate the run before the recorded outcome is consumed.
- Recorded tools match the parent model's logical address, the tool operation and occurrence, the retry attempt, the tool name and complete canonical arguments. An unknown parent cannot borrow another turn's result.
- Recorded model responses must include the data needed to reconstruct assistant messages, including embedded tool requests. A stubbed or live tool supplies its own result, so a missing recorded tool result does not block that combination.
- Preflight checks all selected outcomes and failures, including retries. Completion requires every selected recorded interaction and attempt. Model drift checks apply only to recorded models. See [request matching](request-matching.md) for normalization and strict drift checks.
- Model and tool observations share one execution ID and sequence. Their provenance follows the chosen source. [Capture and read policies](recording-storage.md#configure-capture) still apply. A contract requiring withheld evidence can fail even when the interaction succeeded.
