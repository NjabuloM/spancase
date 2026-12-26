package dev.spancase.core.contract;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ContractsTest {
    private static ExecutionEvent event(int n, Kind kind, String name, int attempt) {
        boolean tool = kind == TOOL_CALL || kind == TOOL_ERROR || kind == TOOL_RESULT;
        var invocation =
                new Invocation(
                        name,
                        tool ? "model" : null,
                        tool ? "run-" + name : "turn",
                        null,
                        null,
                        attempt);
        return new ExecutionEvent(
                "demo",
                "run",
                "event-" + n,
                n,
                invocation,
                kind,
                tool ? STUBBED : LIVE,
                tool ? new Tool(name) : new Model(null, null),
                Instant.EPOCH.plusMillis(n),
                null,
                null,
                new Payload.Omitted("disabled"));
    }

    private static final List<ExecutionEvent> RETRY =
            List.of(
                    event(0, MODEL_REQUEST, "model", 0), event(1, MODEL_RESPONSE, "model", 0),
                    event(2, TOOL_CALL, "find", 0), event(4, TOOL_ERROR, "find", 0),
                    event(7, TOOL_CALL, "find", 1), event(8, TOOL_RESULT, "find", 1),
                    event(9, TOOL_CALL, "create", 0), event(11, TOOL_RESULT, "create", 0));

    @Test
    void countsOnlyStartsIncludingFailedAttemptsAndExplicitRetries() {
        var rules =
                of(
                        require("lookup", tool("find")),
                        prohibit("safety", tool("delete")),
                        count("twice", operation("run-find"), 2, 2),
                        before("order", tool("find"), operation("run-create")),
                        allowTools("list", Set.of("find", "create")),
                        atMost("models", modelCalls(), 1),
                        atMost("tools", toolCalls(), 3),
                        maxDuration("duration", Duration.ofMillis(11)));
        var results = rules.evaluate(RETRY);
        assertEquals(8, results.size());
        for (var result : results) assertEquals(PASSED, result.status());
        assertEquals(results, rules.evaluate(RETRY));
    }

    @Test
    void returnsEveryViolationInRuleThenEventOrderWithoutRawEvents() {
        var rules =
                of(
                        prohibit("safety", tool("find")),
                        count("once", tool("find"), 1, 1),
                        atMost("models", modelCalls(), 0),
                        atMost("tools", toolCalls(), 2),
                        allowTools("approved", Set.of("find")),
                        before("order", tool("create"), tool("find")),
                        noToolErrors("errors"),
                        maxDuration("elapsed", Duration.ofMillis(8)));
        var results = rules.evaluate(RETRY);
        assertEquals(
                List.of(
                        "safety",
                        "once",
                        "models",
                        "tools",
                        "approved",
                        "order",
                        "errors",
                        "elapsed"),
                results.stream().map(ContractResult::id).toList());
        assertTrue(results.stream().allMatch(r -> r.status() == FAILED));
        var issues = results.stream().flatMap(r -> r.findings().stream()).toList();
        assertEquals(
                List.of(
                        PROHIBITED_CALL,
                        PROHIBITED_CALL,
                        TOO_MANY_CALLS,
                        TOO_MANY_CALLS,
                        TOO_MANY_CALLS,
                        TOOL_NOT_ALLOWED,
                        PREREQUISITE_MISSING,
                        PREREQUISITE_MISSING,
                        UNEXPECTED_TOOL_ERROR,
                        DURATION_EXCEEDED),
                issues.stream().map(ContractResult.Finding::code).toList());
        assertEquals(
                List.of(2L, 7L, 7L, 0L, 9L, 9L, 2L, 7L, 4L, 9L),
                issues.stream().map(ContractResult.Finding::sequence).toList());
        assertFalse(results.toString().contains("run-find"));
        assertThrows(UnsupportedOperationException.class, results::clear);
        assertThrows(UnsupportedOperationException.class, results.getFirst().findings()::clear);
    }

    @Test
    void distinguishesMissingCallsFromMissingEvidenceAndIntentionalSkips() {
        var rules =
                of(
                        require("required", tool("lookup")),
                        count("minimum", modelCalls(), 1, 2),
                        before("order", tool("lookup"), tool("create")),
                        maxDuration("clock", Duration.ZERO),
                        output("answer", "true"),
                        noToolErrors("optional").skipped());
        var results = rules.evaluate(List.of());
        assertEquals(
                List.of(FAILED, FAILED, PASSED, NOT_EVALUATED, NOT_EVALUATED, SKIPPED),
                results.stream().map(ContractResult::status).toList());
        assertEquals(REQUIRED_CALL_MISSING, results.getFirst().findings().getFirst().code());
        assertEquals(TOO_FEW_CALLS, results.get(1).findings().getFirst().code());
        results.forEach(r -> r.findings().forEach(f -> assertNull(f.sequence())));
        assertTrue(of().evaluate(RETRY).isEmpty());
    }

    @Test
    void reportsErrorsEvenIfARetryRecovers() {
        var attempt =
                List.of(
                        event(0, MODEL_REQUEST, "model", 0),
                        event(1, MODEL_ERROR, "model", 0),
                        event(2, MODEL_REQUEST, "model", 1),
                        event(3, MODEL_RESPONSE, "model", 1));
        var results =
                of(noModelErrors("model-errors"), noToolErrors("tool-errors")).evaluate(attempt);
        assertEquals(UNEXPECTED_MODEL_ERROR, results.getFirst().findings().getFirst().code());
        assertEquals(PASSED, results.getLast().status());
    }

    @Test
    void clockReversalAfterBudgetBreachMakesTimingUnavailableForEveryBudget() {
        var end =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "end",
                        11,
                        new Invocation("answer", null, "answer", null, null, 0),
                        FINAL_OUTPUT,
                        LIVE,
                        null,
                        Instant.EPOCH.plusMillis(5),
                        null,
                        null,
                        new Payload.Scalar("done"));
        var events =
                List.of(
                        event(0, MODEL_REQUEST, "model", 0),
                        event(10, MODEL_RESPONSE, "model", 0),
                        end);
        var rules =
                of(
                        maxDuration("short", Duration.ofMillis(7)),
                        maxDuration("long", Duration.ofMillis(11)));
        for (var result : rules.evaluate(events)) {
            assertEquals(NOT_EVALUATED, result.status());
            assertEquals(1, result.findings().size());
            var finding = result.findings().getFirst();
            assertEquals(CONTRACT_EVIDENCE_UNAVAILABLE, finding.code());
            assertEquals(ContractResult.EvidenceGap.CLOCK_REVERSED, finding.gap());
            assertEquals(end.sequence(), finding.sequence());
            assertEquals(FINAL_OUTPUT, finding.kind());
        }
    }

    @Test
    void monotonicDurationRetainsTheFirstBreach() {
        var result = of(maxDuration("short", Duration.ofMillis(2))).evaluate(RETRY).getFirst();
        assertEquals(FAILED, result.status());
        assertEquals(1, result.findings().size());
        assertEquals(DURATION_EXCEEDED, result.findings().getFirst().code());
        assertEquals(4L, result.findings().getFirst().sequence());
    }

    @Test
    void refusesMixedOrUnorderedExecutionsAndTreatsClockReversalAsMissingEvidence() {
        var start = RETRY.getFirst();
        var finish = RETRY.getLast();
        var clock = of(maxDuration("elapsed", Duration.ofSeconds(1)));
        var backwards =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "end",
                        12,
                        finish.invocation(),
                        finish.kind(),
                        RECORDED,
                        finish.target(),
                        Instant.EPOCH.minusSeconds(1),
                        null,
                        null,
                        finish.payload());
        assertEquals(NOT_EVALUATED, clock.evaluate(List.of(start, backwards)).getFirst().status());
        var mixed =
                new ExecutionEvent(
                        "demo",
                        "other",
                        "end",
                        12,
                        finish.invocation(),
                        finish.kind(),
                        RECORDED,
                        finish.target(),
                        finish.timestamp(),
                        null,
                        null,
                        finish.payload());
        assertThrows(IllegalArgumentException.class, () -> clock.evaluate(List.of(start, mixed)));
        assertThrows(IllegalArgumentException.class, () -> clock.evaluate(List.of(finish, start)));
        assertThrows(IllegalArgumentException.class, () -> clock.evaluate(List.of(start, start)));
    }

    @Test
    void aChangedTrajectoryOnlyFailsExplicitInvariants() {
        var extra = new ArrayList<>(RETRY);
        extra.add(event(12, TOOL_CALL, "audit", 0));
        extra.add(event(13, TOOL_RESULT, "audit", 0));
        var invariant =
                of(require("lookup", tool("find")), before("order", tool("find"), tool("create")));
        assertEquals(invariant.evaluate(RETRY), invariant.evaluate(extra));
        var budget = of(atMost("capacity", toolCalls(), 3));
        assertEquals(PASSED, budget.evaluate(RETRY).getFirst().status());
        assertEquals(FAILED, budget.evaluate(extra).getFirst().status());
    }

    @Test
    void checksConfigurationAndCopiesAllowlists() {
        var allowed = new HashSet<>(Set.of("find", "create"));
        var rule = allowTools("safe", allowed);
        allowed.clear();
        assertEquals(PASSED, of(rule).evaluate(RETRY).getFirst().status());
        assertThrows(IllegalArgumentException.class, () -> of(rule, rule.skipped()));
        assertThrows(IllegalArgumentException.class, () -> require("bad label", toolCalls()));
        assertThrows(IllegalArgumentException.class, () -> prohibit("sk-123456789", toolCalls()));
        assertThrows(IllegalArgumentException.class, () -> count("calls", toolCalls(), 2, 1));
        assertThrows(IllegalArgumentException.class, () -> atMost("calls", modelCalls(), -1));
        assertThrows(
                IllegalArgumentException.class, () -> maxDuration("time", Duration.ofMillis(-1)));
        assertThrows(IllegalArgumentException.class, () -> output("result", "relative", "true"));
        assertThrows(IllegalArgumentException.class, () -> output("result", "/invalid~3", "true"));
    }
}
