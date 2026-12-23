# Offline replay

Replay runs application logic against a single validated recording. LangChain4j receives recorded assistant responses, tool requests and tool results. The replay API accepts no live model, tool delegate, API key or service URL. The application still runs its own code, so replace every external tool in the test configuration and keep any other side effects isolated.

## Run the example

From the repository root, run `./mvnw verify` or `.\mvnw.cmd verify` in PowerShell. Once the Maven distribution and dependencies are cached, add `-o` to build offline. The [reference test](../spancase-langchain4j/src/test/java/dev/spancase/langchain4j/ReferenceAgentTest.java) replays the committed [customer lookup](../spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl) with strict drift checks. It verifies the answer `Customer 42` and all six observations without constructing the scripted model or a lookup implementation.

## Wire an AI Service

Use a fresh `LangChain4jReplay` for each sequential execution. Provide the original tool specification, a fixture root, and a [policy](recording-storage.md#configure-capture) that permits the required fields. The operation suppliers must reproduce the logical addresses used at [capture](langchain4j-capture.md#identity-and-scope).

```java
var store = new RecordingStore(root, "lookup", policy);
var replay = new LangChain4jReplay(store, "example", "offline");
var model = replay.model(() -> Operation.positional("model-turn"));
var lookup = replay.tool(() -> Operation.once("lookup"));
var assistant = AiServices.builder(Assistant.class)
        .chatModel(model)
        .toolProvider(request -> ToolProviderResult.builder()
                .add(specification, lookup).build())
        .build();

String answer = assistant.answer("Find a customer");
replay.warnings().forEach(System.err::println);
replay.verifyComplete();
```

Import `LangChain4jReplay` and `Operation` from `dev.spancase.langchain4j`, `RecordingStore` from `dev.spancase.core.recording`, `dev.langchain4j.service.AiServices` and `dev.langchain4j.service.tool.ToolProviderResult`. The example assumes an `Assistant` interface with a `String answer(String prompt)` method. See the reference test for the exact schema and permitted field names.

The default model uses `ModelProvider.OTHER` and empty defaults. For another configuration, supply `replay.model(provider, defaults, operationSupplier)` with the expected provider and `ChatRequestParameters`. LangChain4j applies request overrides to those defaults. Replay compares the resulting request and returns the recorded decision. A changed prompt cannot predict a new model's response.

## Checks and diagnostics

1. The store reads the recording once, verifies the bundle and applies current privacy restrictions. Before the first substitution, `ReplaySession` requires complete tool arguments, model responses, tool results and failures for **every** attempt. A later success cannot repair an earlier gap. Missing required evidence raises `RecordingException` with `RECORDING_PAYLOAD_UNAVAILABLE` and the one-based event number.
2. The adapter decodes all responses and failures and checks tool correlations. Malformed or unsupported data fails with `REPLAY_INCOMPATIBLE_PAYLOAD`. Duplicate call IDs in a response or an ambiguous association between a recorded tool call and its parent fail with `REPLAY_TOOL_ID_UNRESOLVED`. Diagnostics exclude raw values.
3. At each call, the [request matcher](request-matching.md) selects the logical address and retry attempt. Tool name and canonical arguments must match under every policy. The assistant response retains its original call IDs. Runtime IDs may differ, but one ID cannot identify two siblings in the same response.
4. The default `WARN` policy records model drift and unavailable comparisons in `warnings()`. For strict checks, pass `RequestMatcher.DriftPolicy.FAIL` and `Normalization.NONE` as the last two constructor arguments. Strict replay rejects known gaps in recorded model input during preflight. It checks incoming evidence before returning an outcome. `IGNORE` skips model comparison alone.
5. Call `verifyComplete()` at the end. It closes the adapter and fails on skipped interactions or retries. Inspect `unconsumed()` for the full list. A rejected interaction invalidates that adapter run. A recorded exception completes its attempt and permits an explicit retry using `operation.retry()`.

`events()` returns filtered observations with `RECORDED` provenance. Capture switches control which payloads these observations retain. Reading a fixture requires the appropriate field permissions even if all new payload capture is disabled. The original bundle is unchanged.

## Supported boundaries

- One thread, sequential synchronous calls, text assistant messages, structured tool requests and text or JSON tool results. JSON values are reconstructed in canonical form. Original formatting, arbitrary framework attributes and provider internals are unavailable.
- Recorded failures carry a type only. The adapter reproduces `IllegalArgumentException`, `IllegalStateException`, `UnsupportedOperationException`, `RuntimeException` and `NoSuchElementException` without the original message. It rejects unknown types during preflight and never loads a class named in a fixture.
- A recorded `ToolReportedError` exposes the error flag with empty contents via `executeWithContext`. The string-only `execute` method signals it with `IllegalStateException`. Private error text was excluded at capture.
- For framework-neutral tests, `store.replay(recordingId)` creates a [ReplaySession](../spancase-core/src/main/java/dev/spancase/core/recording/ReplaySession.java). Feed each incoming `MODEL_REQUEST` or `TOOL_CALL` to `next` to obtain its original recorded outcome. Pairing uses the full invocation and attempt, even when sibling results arrive out of order. Your adapter must validate its own response formats before consuming any outcome.
