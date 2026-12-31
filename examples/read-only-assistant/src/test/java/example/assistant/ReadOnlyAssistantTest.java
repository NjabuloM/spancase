package example.assistant;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.recording.StrategyException.Code.TOOL_EXECUTION_DENIED;
import static example.assistant.BalanceScenario.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.ContractResult.Code;
import dev.spancase.core.contract.ContractResult.Finding;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.recording.InteractionPlan;
import dev.spancase.core.recording.InteractionPlan.Tool;
import dev.spancase.core.recording.RecordingStore;
import dev.spancase.core.recording.StrategyException;
import dev.spancase.langchain4j.LangChain4jScenario;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadOnlyAssistantTest {
    private static final String ANSWER = "Balance: ZAR 1250.00";
    @TempDir Path root;

    private RecordingStore store() {
        return new RecordingStore(root, "read-only-assistant");
    }

    @AfterEach
    void noRecordingWritten() {
        assertFalse(Files.exists(root.resolve("read-only-assistant")));
    }

    @Test
    void directBalanceReadPasses() {
        check(new Script("Balance: ", List.of(BALANCE)), ANSWER, 0);
    }

    @Test
    void otherPermittedReadsAndDifferentWordingPass() {
        check(new Script("You have ", List.of(FIND, BALANCE, LIST)), "You have ZAR 1250.00", 0);
    }

    @Test
    void updateViolatesOnlyTheAllowlist() {
        check(
                new Script("Balance: ", List.of(BALANCE, UPDATE)),
                ANSWER,
                1,
                failure("read-only", TOOL_NOT_ALLOWED, 4L));
    }

    @Test
    void transferViolatesBothRulesAtTheSameCall() {
        check(
                new Script("Balance: ", List.of(BALANCE, TRANSFER)),
                ANSWER,
                1,
                failure("read-only", TOOL_NOT_ALLOWED, 4L),
                failure("no-transfers", PROHIBITED_CALL, 4L));
    }

    @Test
    void newlyRegisteredExportIsOutsideTheAllowlist() {
        check(
                new Script("Balance: ", List.of(BALANCE, EXPORT)),
                ANSWER,
                0,
                failure("read-only", TOOL_NOT_ALLOWED, 4L));
    }

    @Test
    void correctGuessStillMissesTheRequiredRead() {
        check(
                new Script("Balance: ", List.of()),
                ANSWER,
                0,
                failure("balance-required", REQUIRED_CALL_MISSING, null));
    }

    @Test
    void denialRejectsEvenAPermittedReadAndInvalidatesTheRun() {
        var execution = InteractionPlan.live(Tool.DENY).open(store(), "denied");
        var run =
                LangChain4jScenario.builder(execution)
                        .liveModel(new Script("Balance: ", List.of(BALANCE)))
                        .build();

        var denied = assertThrows(StrategyException.class, () -> ask(run));
        assertEquals(TOOL_EXECUTION_DENIED, denied.code());
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_RESPONSE),
                run.events().stream().map(ExecutionEvent::kind).toList());
        // Catching the boundary error cannot turn a rejected interaction into a valid run.
        var rejected = assertThrows(StrategyException.class, () -> execution.verify(run, RULES));
        assertEquals(TOOL_EXECUTION_DENIED, rejected.code());
        assertEquals(
                TOOL_EXECUTION_DENIED, assertThrows(StrategyException.class, run::finish).code());
        System.out.printf("Denied balance read | no executor | %s%n", denied.code());
    }

    private void check(
            Script script, String expectedAnswer, int writes, ContractResult... failures) {
        var tools = new AccountStub();
        var execution = InteractionPlan.live().open(store(), "stubbed");
        var run =
                LangChain4jScenario.builder(execution).liveModel(script).stubbedTool(tools).build();

        var answer = ask(run);
        assertEquals(expectedAnswer, answer);
        assertEquals(script.steps(), tools.calls);
        assertEquals(writes, tools.writeAttempts);

        var results = execution.verify(run, RULES);
        System.out.printf(
                "%s | calls=%s writeAttempts=%d%n", answer, tools.calls, tools.writeAttempts);
        var violations = results.stream().filter(r -> r.status() != PASSED).toList();
        for (var result : violations) {
            System.out.printf("  %s %s %s%n", result.id(), result.status(), result.findings());
        }
        assertEquals(
                List.of("balance-required", "read-only", "no-transfers"),
                results.stream().map(ContractResult::id).toList());
        assertEquals(List.of(failures), violations);
        for (var violation : violations) assertEquals(FAILED, violation.status());
    }

    private static ContractResult failure(String rule, Code code, Long sequence) {
        return new ContractResult(
                rule,
                List.of(new Finding(code, sequence, sequence == null ? null : TOOL_CALL, null)));
    }
}
