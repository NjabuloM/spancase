# JUnit 5 scenarios

Use `record` for a new candidate and `replay` or `replayBaseline` for offline tests. Use [`SpanCaseExtension.run`](interaction-strategies.md) to select model and tool strategies independently. Use [`SpanCaseExtension.verify`](live-verification.md) when the test must observe a live model invocation and evaluate its behaviour.

## Run the budget example

From the repository root with JDK 21, run the [customer lookup test](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/SpanCaseExtensionTest.java) with synthetic data and no provider credentials.

**Linux or macOS**

```bash
./mvnw -pl spancase-junit-jupiter -am "-Dtest=SpanCaseExtensionTest#successfulLookupStillViolatesAOneTurnBudget" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl spancase-junit-jupiter -am "-Dtest=SpanCaseExtensionTest#successfulLookupStillViolatesAOneTurnBudget" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```text
EXECUTION  PASS  Customer lookup completed
REPLAY     PASS  All six events verified offline
CONTRACT   FAIL  Model invocation budget exceeded (allowed 1, observed 2)
```

The first model call requests a lookup. The second turns the tool result into the correct answer. The inner Jupiter test checks the answer and replays every interaction, then fails on the second model request at sequence 4. The outer test passes only when it sees the expected `TOO_MANY_CALLS` violation.

## Record a candidate

Add `dev.spancase:spancase-junit-jupiter`, your adapter (here `dev.spancase:spancase-langchain4j`) and the Jupiter engine to your test classpath. Register one scenario per class. The extension creates a fresh adapter for each invocation. This one-turn example uses a synthetic model and saves a candidate under `fixtures/greeting/recordings/v1` in the test working directory.

```java
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.STUBBED;
import static dev.spancase.core.recording.CapturePolicy.Category.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.data.message.AiMessage;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.*;
import dev.spancase.junit.jupiter.*;
import dev.spancase.langchain4j.*;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class GreetingTest {
    static final CapturePolicy policy = new CapturePolicy(
            Set.of(MODEL_REQUEST, MODEL_RESPONSE, FINAL_OUTPUT),
            Set.of("messages", "message", "role", "content"),
            Map.of(), Set.of(), Map.of());
    static final RecordingStore store = new RecordingStore(Path.of("fixtures"), "greeting", policy);
    static final Contracts rules = of(atMost("turns", modelCalls(), 1),
            output("answer", "{\"const\":\"Hello\"}"));

    @RegisterExtension
    static final SpanCaseExtension scenario = SpanCaseExtension.record(
            store, "v1", STUBBED, STUBBED, rules, LangChain4jCapture::new);

    @Test
    void greet(LangChain4jCapture capture, ScenarioOutput output) {
        var stub = new ChatModel() {
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(AiMessage.from("Hello")).build();
            }
        };
        var model = capture.model(stub, STUBBED, () -> Operation.once("greet"));
        String answer = model.chat("Say hello");
        assertEquals("Hello", answer);
        output.submit(new Payload.Scalar(answer));
    }
}
```

Choose the model and tool strategies independently in that order. Each accepts `STUBBED` or `LIVE` during recording. The [capture decorators](langchain4j-capture.md#wrap-the-delegates) require matching declarations. Supply your own isolated delegates. A live delegate can have real side effects.

Use a separate `@Test` method for each managed scenario. Dynamic children have a different lifecycle from their factory. SpanCase rejects `@TestFactory` and composed factory annotations with `UNSUPPORTED_TEST_FACTORY` before creating the adapter or invoking the factory.

SpanCase completes the run when Jupiter closes the invocation store, after application teardown and all extensions' `AfterEachCallback` methods. This also works with `junit.jupiter.extensions.store.close.autocloseable.enabled=false`. An aborted test, thrown assertion, failed teardown callback or incomplete interaction prevents publication. A failure in a later store resource or class-level cleanup cannot undo publication.

SpanCase writes the immutable candidate before checking its retained events, so a contract violation leaves the candidate available for inspection. Use a new candidate ID for each recording. Reusing an ID fails with `RECORDING_ID_COLLISION`.

## Replay a fixture

Keep the imports, policy, store and rules. Replace the extension field and test method with these members.

```java
@RegisterExtension
static final SpanCaseExtension scenario = SpanCaseExtension.replay(
        store, "v1", rules, LangChain4jReplay::new)
        .matching(RequestMatcher.DriftPolicy.FAIL, Normalization.NONE);

@Test
void greet(LangChain4jReplay replay, ScenarioOutput output) {
    var model = replay.model(() -> Operation.once("greet"));
    String answer = model.chat("Say hello");
    assertEquals("Hello", answer);
    output.submit(new Payload.Scalar(answer));
}
```

Replay supplies recorded model and tool outcomes. Use `replay.tool(() -> Operation.once("lookup"))` for a tool with that logical address. SpanCase validates the fixture before running the test and checks completion afterwards. A missing fixture or baseline stops setup. Replay never starts recording or falls back to a live delegate. A rejected interaction still fails the test if application code catches the mismatch.

The default [drift policy](request-matching.md) is `WARN` with no normalization. `FAIL` rejects changed or unavailable model inputs. `IGNORE` skips model comparison. Tool checks stay strict. [Offline replay](deterministic-replay.md) supports sequential, non-streaming calls and cannot predict a live model's reaction to a changed prompt.

The optional `ScenarioOutput` parameter accepts one application result on the scenario thread. Submit it after the last interaction. Output contracts check this run's value, including during replay. They require an explicit final output even when the last model response is available. SpanCase chooses an unused name for the output event, so application operations can use `final-output` with any occurrence policy.

## Read test results

Jupiter report entries include `spancase.setup` with enabled and disabled categories and replay limits, `spancase.recording` with the selected replay ID, `spancase.warning` for model drift and `spancase.contract` for each evaluated rule. Listener and build tool support determines which entries appear on the console.

| Contract result | JUnit outcome |
|---|---|
| `PASSED` | The rule passes. |
| `FAILED` | The test fails with the rule ID and findings. |
| `NOT_EVALUATED` | The test fails with `CONTRACT_EVIDENCE_UNAVAILABLE` even when another rule passes. |
| `SKIPPED` | An explicitly skipped rule is reported. Chain `.onSkip(SpanCaseExtension.SkipPolicy.FAIL)` to fail the test too. |

`ScenarioFailure.contractResults()` retains individual results when contracts fail. SpanCase omits payloads, expected and actual assertion values, and source exception text from its diagnostics. Unrecognised exceptions in managed test methods appear as `SCENARIO_EXECUTION_FAILED`. Application logs and other extensions have their own privacy controls.

The default store captures metadata only. Enable just the [categories and safe fields](recording-storage.md#configure-capture) needed for the test. Missing responses, arguments, results or failures can prevent replay. Incomplete model requests can prevent drift checks. Review every file before committing a fixture.

## Approve a baseline

When a baseline already exists, [compare the sealed candidate](behavioral-diff.md#review-and-promote-a-candidate) before approving its replacement.

After reviewing the candidate, run this explicit developer action separately from the test lifecycle, using the same store and current rules.

```java
Baseline approved = GreetingTest.store.update("v1", GreetingTest.rules);
```

The store reloads and validates the sealed candidate and evaluates all supplied [contracts](behavioral-contracts.md) against its stored evidence under current privacy rules. Only `PASSED` results qualify. Inspect `RecordingException.contractResults()` on rejection. If the scenario has no rules, a deliberate call to `store.update("v1", Contracts.of())` constitutes approval.

The [publication lock](ADR/ADR-004-recording-and-baseline-lifecycle.md#publication-lock) covers atomic installation or replacement of `baseline.json`. The pointer identifies the candidate and schema and stores the contract fingerprint and passing results. If the filesystem refuses atomic replacement, the previous pointer stays in place. The candidate stays unchanged.

Use `store.baseline()` to inspect the validated selection. To follow the approved recording, change the replay extension field to the following. Each test resolves the baseline once and evaluates its current rules independently.

```java
@RegisterExtension
static final SpanCaseExtension scenario = SpanCaseExtension.replayBaseline(
        store, rules, LangChain4jReplay::new);
```
