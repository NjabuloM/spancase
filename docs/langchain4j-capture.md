# Recording a LangChain4j execution

The [LangChain4j 1.25.0 adapter](../spancase-langchain4j/src/main/java/dev/spancase/langchain4j/LangChain4jCapture.java) decorates a synchronous `ChatModel` and each `ToolExecutor` for one sequential execution. Inherited `chat` overloads use LangChain4j's standard parameter merge and capture the resulting request at `doChat`. Custom overloads receive the original arguments and options directly. Tool calls preserve the memory ID and invocation context. The application decides when to publish and whether the overall execution succeeded.

## Run the reference agent

Run `./mvnw verify` from the repository root, or `.\mvnw.cmd verify` in PowerShell. [ReferenceAgentTest](../spancase-langchain4j/src/test/java/dev/spancase/langchain4j/ReferenceAgentTest.java) runs LangChain4j's AI Service loop using a scripted model and a synthetic customer lookup. It needs no provider credentials or external tool service.

| Sequence | Observation | Logical invocation |
|---|---|---|
| 0, 1 | Model receives a question and requests a lookup | `model-turn[0]` |
| 2, 3 | Tool receives a customer ID and returns `Customer 42` | `lookup` under `model-turn[0]` |
| 4, 5 | Model receives the history and answers | `model-turn[1]` |

Each run writes a fresh candidate under `spancase-langchain4j/target/reference-fixtures/run-*/lookup/recordings/example/`. The test reloads it, checks the evidence required for promotion and compares the interactions with the committed [manifest](../spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/manifest.json) and [event stream](../spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl). Timestamps and durations vary. The example is a candidate and has no baseline pointer.

## Wrap the delegates

Create the capture on the thread running the agent. Supply an existing `ChatModel`, `ToolSpecification`, `ToolExecutor` and an AI Service interface with an `answer(String)` method. This example assumes a live model and a stub tool.

```java
var capture = new LangChain4jCapture("lookup", "run-1");
var model = capture.model(chatModel, Provenance.LIVE,
        () -> Operation.positional("model-turn"));
var tool = capture.tool(executor, Provenance.STUBBED,
        () -> Operation.once("lookup"));
var assistant = AiServices.builder(Assistant.class)
        .chatModel(model)
        .toolProvider(request -> ToolProviderResult.builder().add(specification, tool).build())
        .build();

String answer = assistant.answer("Find a customer");
var candidate = capture.save(Path.of("fixtures"), "review-1",
        Outcome.SUCCEEDED, RecordingStore.Storage.INLINE);
```

Import `LangChain4jCapture` and `Operation` from `dev.spancase.langchain4j`, `Provenance` and `Outcome` from `dev.spancase.core.event.ExecutionEvent`, and `dev.spancase.core.recording.RecordingStore`. The other types are `java.nio.file.Path`, `dev.langchain4j.service.AiServices` and `dev.langchain4j.service.tool.ToolProviderResult`.

Use a fresh recording ID for each candidate. After a delegate throws, the application can save a failed execution with `Outcome.FAILED`. A handled error can also be part of a successful run. A successful save closes capture for that execution.

## Select evidence

The two-argument constructor records metadata only. Pass a [CapturePolicy](recording-storage.md#configure-capture) as the third argument to allow payloads. Review `policy.enabled()` before running. The reference test shows the exact approved keys for the synthetic fixture.

- Requests include text messages, tool definitions and supported effective settings. The numeric `outputLimit` field is LangChain4j's `maxOutputTokens`. The adapter records the provider and safe model name as metadata. For standard parameters, [drift checks](request-matching.md#fingerprint-inputs) include defaults after request overrides. Opaque `chat` overrides and provider-specific parameter classes leave incomplete evidence, so comparison is unavailable. Arbitrary attributes are excluded.
- Responses include the assistant message and, when permitted, structured tool requests with their original call IDs. Approve `message`, `messages`, `role`, `content` and the nested keys you need. Retaining tool arguments in a response requires both model response and tool argument capture. The same category checks apply to subsequent prompts.
- Tool arguments must be JSON objects. Tool results can be text or structured JSON objects and arrays. The adapter parses JSON before filtering, including dynamic keys. Duplicate keys, malformed structured input and unsupported content are withheld. JSON formatting is lost in conversion.
- The model call starts before request construction and parameter merging. If setup fails before the effective request is available, capture records one `MODEL_REQUEST` with unavailable input and one `MODEL_ERROR`, then propagates the original exception. An explicit retry can reuse that invocation even when the failed attempt had no model metadata.
- Enable `Category.FAILURE` and allow `failureType` to retain the exception type. For thrown tool failures also allow `failureStage`. The adapter records `EXECUTION` when the executor throws and `RESULT_READ` when a lazy read throws. Observing lazy reads also requires `Category.TOOL_RESULT`.
- An executor returning `isError() == true` produces `TOOL_ERROR` with type `ToolReportedError` and withheld content. The recording can document a successful recovery, but [replay](deterministic-replay.md#failure-handling) cannot reconstruct the required message. Exception messages, stack traces and raw reported errors stay private.
- `capture.events()` returns an immutable, filtered snapshot. Missing evidence limits replay and request comparison. Inspect fixtures before committing, especially free text that may repeat a sensitive value.

## Lazy tool results

With tool result capture enabled, the adapter wraps a successful supplier-backed `ToolExecutionResult` and preserves its result object and attributes. LangChain4j can execute several sibling tools sequentially before reading their results. Each result retains its invocation and parent even if the caller reads the results in a different order.

The first read records one `TOOL_RESULT` on success. A supplier returning `null` produces LangChain4j's empty contents list and a captured JSON null. If the supplier throws, the adapter records `TOOL_ERROR` and rethrows the original exception. The adapter never retries the supplier.

Read all pending results on the capture thread before the next model turn or publication. Snapshots and saves never force a read. A premature save can be retried after every result has been read. Re-entering capture from a running delegate or supplier, starting another turn too soon or violating invocation identity invalidates the run even if the framework catches the error.

Metadata-only capture leaves the result untouched and observes only the executor return. Failures during a later read are outside that boundary. Eager results and reported errors also retain their original object identity.

## Identity and scope

Declare the source of each delegate explicitly. Use `LIVE` for actual execution, `STUBBED` for a fake and `RECORDED` for a delegate supplying recorded data. These labels describe provenance. Capture always invokes the supplied delegate. Use the [request matcher](request-matching.md) to compare observations with a recording or [offline replay](deterministic-replay.md) to supply recorded outcomes.

The operation supplier runs once per intercepted call. Follow [ADR-002](ADR/ADR-002-request-identity-and-replay-matching.md) when selecting a policy.

- `Operation.once("lookup")` permits one logical invocation under its parent.
- `Operation.keyed("lookup", "primary")` assigns a semantic occurrence key. Choose keys from application logic and keep them independent of payloads and provider IDs.
- `Operation.positional("model-turn")` declares invariant count and order. Positions start at zero per parent and operation.
- Return `operation.retry()` only for another attempt of a failed call. A positional retry reuses the latest position. Provider-internal retries remain invisible.

The first resolved model target stays fixed for the retry group. A setup failure with no target leaves that choice intact. The adapter checks the original provider, model name and input profile before calling the model, even when privacy rules hide those labels. It keeps the original target in memory for retry validation and releases it on success, publication or invalidation. Use a distinct logical operation for deliberate model failover.

The current successful model response supplies the parent of its tool calls. A new model request closes that response's tool window. Call ID, tool name and the exact argument string must agree with the pending request, including whitespace. An absent call ID can correlate only when unique within the response. This in-memory check runs even when argument capture is disabled. It adds no arguments or hashes to the fixture. Unknown, stale, ambiguous or consumed calls fail before the tool runs. Invalid identity prevents publication. Streaming, asynchronous or parallel execution, multimodal replay and nested agents are outside this adapter's scope.
