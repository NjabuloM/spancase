package example.lookup;

import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static dev.spancase.core.recording.BehaviorDiff.Category.*;
import static dev.spancase.core.recording.CapturePolicy.Category.*;
import static example.lookup.CustomerScenario.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.recording.*;
import dev.spancase.langchain4j.LangChain4jCapture;
import dev.spancase.langchain4j.LangChain4jScenario;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Run the public APIs as a consumer, with an isolated store for each demonstration. */
class CustomerWorkflowTest {
    private static final CapturePolicy SYNTHETIC =
            new CapturePolicy(
                    Set.of(MODEL_REQUEST, MODEL_RESPONSE, TOOL_ARGUMENTS, TOOL_RESULT),
                    Set.of(
                            "messages",
                            "message",
                            "role",
                            "content",
                            "toolCalls",
                            "name",
                            "callId",
                            "arguments",
                            "customerId",
                            "tools",
                            "description",
                            "parameters",
                            "type",
                            "properties",
                            "required",
                            "additionalProperties",
                            "strict",
                            "toolChoice"),
                    Map.of(),
                    Set.of(),
                    Map.of());

    private RecordingStore store;

    @Test
    void reviewPromptChange() throws IOException {
        var root =
                Files.createTempDirectory(
                        Files.createDirectories(Path.of("target", "workflows")), "run-");
        store = new RecordingStore(root, SCENARIO, SYNTHETIC);
        System.out.println("FILES   " + root.resolve(SCENARIO));
        System.out.println("CAPTURE Synthetic data only " + new TreeSet<>(SYNTHETIC.enabled()));

        record("v1", QUESTION, "42");
        assertFalse(Files.exists(root.resolve(SCENARIO).resolve("baseline.json")));
        System.out.println("RECORD  v1 saved as a candidate");
        store.update("v1", RULES);
        assertEquals("v1", store.baseline().recordingId());
        System.out.println("APPROVE Explicitly selected v1 as the first baseline");
        replay("v1", QUESTION);

        var verification = InteractionPlan.live().open(store, "verify");
        var model = new LocalModel("42");
        var run = live(verification, model);
        assertEquals(NAME, ask(run, REVISED));
        requirePassing(verification.verify(run, RULES));
        assertEquals(2, model.calls);
        System.out.println("VERIFY  Revised prompt passed with a local model and stubbed tool");

        var comparison = InteractionPlan.live().openDiff(store, "diff", Normalization.NONE);
        var fresh = live(comparison, new LocalModel("42"));
        assertEquals(NAME, ask(fresh, REVISED));
        var result = comparison.diff(fresh, RULES);
        requirePassing(result.contracts());
        checkPromptChange(result.diff());
        System.out.println("DIFF    MODEL_REQUEST_DRIFT with all contracts passing");

        // Approval checks the immutable candidate again, even after a successful live run.
        record("wrong-id", REVISED, "43");
        var rejected =
                assertThrows(RecordingException.class, () -> store.update("wrong-id", RULES));
        assertEquals(RecordingException.Code.BASELINE_CANDIDATE_INELIGIBLE, rejected.code());
        var failures =
                rejected.contractResults().stream()
                        .filter(check -> check.status() != ContractResult.Status.PASSED)
                        .toList();
        assertEquals(
                List.of("correct-customer"), failures.stream().map(ContractResult::id).toList());
        assertEquals(
                ContractResult.Code.ARGUMENT_SCHEMA_VIOLATION,
                failures.getFirst().findings().getFirst().code());
        assertEquals("v1", store.baseline().recordingId());
        System.out.println("REJECT  Wrong customer ID blocked, v1 still selected");

        record("v2", REVISED, "42");
        checkPromptChange(store.diff("v2", Normalization.NONE));
        assertEquals("v1", store.baseline().recordingId());
        store.update("v2", RULES);
        assertEquals("v2", store.baseline().recordingId());
        System.out.println("UPDATE  Explicitly approved the reviewed v2 candidate");
        replay("v2", REVISED);
    }

    @Test
    void repeatedLookupFailsTheCountContract(@TempDir Path root) {
        var execution =
                InteractionPlan.live()
                        .open(new RecordingStore(root, SCENARIO, SYNTHETIC), "repeat");
        var run = live(execution, new LocalModel("42", "42"));
        ask(run, REVISED);
        var violations =
                execution.verify(run, RULES).stream()
                        .filter(result -> result.status() != ContractResult.Status.PASSED)
                        .toList();
        assertEquals(List.of("one-lookup"), violations.stream().map(ContractResult::id).toList());
        var finding = violations.getFirst().findings().getFirst();
        assertEquals(ContractResult.Code.TOO_MANY_CALLS, finding.code());
        assertEquals(4L, finding.sequence());
    }

    private void record(String candidate, String question, String id) {
        var executionId = "record-" + candidate;
        var capture = new LangChain4jCapture(SCENARIO, executionId, SYNTHETIC);
        CustomerLookup.answer(
                question,
                capture.model(new LocalModel(id), STUBBED, CustomerScenario::turn),
                capture.tool(DIRECTORY, STUBBED, CustomerScenario::lookup));
        store.record(
                candidate, executionId, SUCCEEDED, capture.finish(), RecordingStore.Storage.INLINE);
    }

    private void replay(String expected, String question) {
        var execution =
                InteractionPlan.baseline(
                                InteractionPlan.Model.RECORDED, InteractionPlan.Tool.RECORDED)
                        .open(
                                store,
                                "replay-" + expected,
                                RequestMatcher.DriftPolicy.FAIL,
                                Normalization.NONE);
        assertEquals(expected, execution.replay().orElseThrow().recording().recordingId());
        var run = LangChain4jScenario.builder(execution).build();
        assertEquals(NAME, ask(run, question));
        var events = run.finish();
        assertEquals(6, events.size());
        assertTrue(events.stream().allMatch(event -> event.provenance() == RECORDED));
        requirePassing(RULES.evaluate(events));
        System.out.println(
                "REPLAY  " + expected + " passed offline without model or tool delegates");
    }

    private static void requirePassing(List<ContractResult> results) {
        assertFalse(results.isEmpty());
        for (var result : results)
            assertEquals(ContractResult.Status.PASSED, result.status(), result::id);
    }

    private static void checkPromptChange(BehaviorDiff diff) {
        assertEquals("v1", diff.baselineId());
        assertTrue(diff.unavailable().isEmpty(), diff::toString);
        // Elapsed time can vary. Both model turns include the revised prompt.
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT, MODEL_REQUEST_DRIFT),
                diff.changes().stream()
                        .filter(
                                change ->
                                        change.category() != EXECUTION_BUDGET
                                                || change.kind() != null)
                        .map(BehaviorDiff.Change::category)
                        .toList());
    }

    /**
     * A deterministic two-turn model for CI. Only the name returned by the tool becomes the answer.
     */
    private static final class LocalModel implements ChatModel {
        private final ToolExecutionRequest[] lookups;
        private int calls;

        LocalModel(String... customerIds) {
            lookups = new ToolExecutionRequest[customerIds.length];
            for (int i = 0; i < customerIds.length; i++) {
                lookups[i] =
                        ToolExecutionRequest.builder()
                                .id("call-" + (i + 1))
                                .name(CustomerLookup.LOOKUP)
                                .arguments("{\"customerId\":\"" + customerIds[i] + "\"}")
                                .build();
            }
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            calls++;
            if (request.messages().getLast() instanceof ToolExecutionResultMessage result)
                return ChatResponse.builder().aiMessage(AiMessage.from(result.text())).build();
            return ChatResponse.builder().aiMessage(AiMessage.from(lookups)).build();
        }
    }
}
