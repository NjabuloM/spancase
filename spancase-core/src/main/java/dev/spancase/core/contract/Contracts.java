package dev.spancase.core.contract;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.EvidenceGap.*;
import static dev.spancase.core.contract.ContractResult.Finding.at;
import static dev.spancase.core.contract.ContractResult.Finding.unavailable;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;

import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.spancase.core.contract.ContractResult.Code;
import dev.spancase.core.contract.ContractResult.Finding;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Tool;
import dev.spancase.core.recording.CapturePolicy;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;
import java.util.function.*;

/** Immutable behavioural invariants for one execution, independent of provenance and baselines. */
public final class Contracts {
    private static final CapturePolicy LABELS = CapturePolicy.metadataOnly();
    private final List<Rule> rules;

    private Contracts(List<Rule> rules) {
        var ids = new HashSet<String>();
        for (var rule : rules)
            if (!ids.add(rule.id)) throw new IllegalArgumentException("Duplicate contract ID");
        this.rules = rules;
    }

    public static Contracts of(Rule... rules) {
        return new Contracts(List.of(rules));
    }

    /**
     * Evaluate a snapshot in declaration order. Each opening event counts once, including retries.
     */
    public List<ContractResult> evaluate(List<ExecutionEvent> execution) {
        var events = List.copyOf(execution);
        long previous = -1;
        for (var event : events) {
            if (!event.scenarioId().equals(events.getFirst().scenarioId())
                    || !event.executionId().equals(events.getFirst().executionId())
                    || event.sequence() <= previous)
                throw new IllegalArgumentException(
                        "Expected one execution in strictly increasing sequence order");
            previous = event.sequence();
        }
        return rules.stream()
                .map(rule -> new ContractResult(rule.id, rule.check.apply(events)))
                .toList();
    }

    static void checkLabel(String label) {
        if (LABELS.optionalLabel(label) == null)
            throw new IllegalArgumentException("Invalid contract label");
    }

    /** Check IDs before using them in scenario reports or baseline metadata. */
    public void validateLabels(CapturePolicy policy) {
        for (var rule : rules)
            if (policy.optionalLabel(rule.id) == null)
                throw new IllegalArgumentException("Restricted contract ID");
    }

    /** ADR-004. The digest identifies the declarations, never observed execution data. */
    public String fingerprint() {
        var declarations = new TreeMap<String, List<?>>();
        for (var rule : rules) declarations.put(rule.id, rule.declaration);
        try {
            var bytes =
                    new JsonMapper()
                            .writeValueAsBytes(List.of("spancase-contracts-v1", declarations));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot fingerprint contract declarations");
        }
    }

    public static final class Rule {
        private final String id;
        private final List<?> declaration;
        private final Function<List<ExecutionEvent>, List<Finding>> check;

        private Rule(
                String id,
                List<?> declaration,
                Function<List<ExecutionEvent>, List<Finding>> check) {
            checkLabel(id);
            this.id = id;
            this.declaration = declaration;
            this.check = check;
        }

        /** Explicit opt-out. Missing evidence never selects this path. */
        public Rule skipped() {
            return new Rule(
                    id,
                    List.of("skip", declaration),
                    events -> List.of(at(INTENTIONALLY_SKIPPED, null)));
        }
    }

    /** A selector matches call starts only, never their responses or errors. */
    public static final class Calls {
        private final Predicate<ExecutionEvent> matches;

        private final List<String> declaration;

        private Calls(List<String> declaration, Predicate<ExecutionEvent> filter) {
            this.declaration = declaration;
            matches =
                    event ->
                            event.outcome() == ExecutionEvent.Outcome.STARTED && filter.test(event);
        }
    }

    public static Calls tool(String name) {
        checkLabel(name);
        return new Calls(
                List.of("tool", name), e -> e.target() instanceof Tool t && name.equals(t.name()));
    }

    public static Calls operation(String name) {
        checkLabel(name);
        return new Calls(List.of("operation", name), e -> name.equals(e.invocation().operation()));
    }

    public static Calls modelCalls() {
        return new Calls(List.of("models"), e -> e.kind() == MODEL_REQUEST);
    }

    public static Calls toolCalls() {
        return new Calls(List.of("tools"), e -> e.kind() == TOOL_CALL);
    }

    public static Rule require(String id, Calls calls) {
        Objects.requireNonNull(calls);
        return new Rule(
                id,
                List.of("require", calls.declaration),
                events ->
                        events.stream().anyMatch(calls.matches)
                                ? List.of()
                                : List.of(at(REQUIRED_CALL_MISSING, null)));
    }

    public static Rule prohibit(String id, Calls calls) {
        return reject(id, calls.matches, PROHIBITED_CALL, calls.declaration);
    }

    public static Rule atMost(String id, Calls calls, int limit) {
        return count(id, calls, 0, limit);
    }

    /** Inclusive bounds. A shortfall has no offending event. */
    public static Rule count(String id, Calls calls, int min, int max) {
        Objects.requireNonNull(calls);
        if (min < 0 || max < min) throw new IllegalArgumentException("Invalid call count bounds");
        return new Rule(
                id,
                List.of("count", calls.declaration, min, max),
                events -> {
                    var findings = new ArrayList<Finding>();
                    int seen = 0;
                    for (var event : events)
                        if (calls.matches.test(event) && ++seen > max)
                            findings.add(at(TOO_MANY_CALLS, event));
                    if (seen < min) findings.add(at(TOO_FEW_CALLS, null));
                    return findings;
                });
    }

    /** Each dependent call requires a strictly earlier prerequisite. Use require for presence. */
    public static Rule before(String id, Calls prerequisite, Calls dependent) {
        Objects.requireNonNull(prerequisite);
        Objects.requireNonNull(dependent);
        return new Rule(
                id,
                List.of("before", prerequisite.declaration, dependent.declaration),
                events -> {
                    var findings = new ArrayList<Finding>();
                    for (var event : events) {
                        if (dependent.matches.test(event))
                            findings.add(at(PREREQUISITE_MISSING, event));
                        if (prerequisite.matches.test(event)) break;
                    }
                    return findings;
                });
    }

    public static Rule allowTools(String id, Set<String> names) {
        var allowed = Set.copyOf(names);
        allowed.forEach(Contracts::checkLabel);
        return reject(
                id,
                e -> e.kind() == TOOL_CALL && !allowed.contains(((Tool) e.target()).name()),
                TOOL_NOT_ALLOWED,
                new TreeSet<>(allowed));
    }

    public static Rule noToolErrors(String id) {
        return reject(id, e -> e.kind() == TOOL_ERROR, UNEXPECTED_TOOL_ERROR);
    }

    public static Rule noModelErrors(String id) {
        return reject(id, e -> e.kind() == MODEL_ERROR, UNEXPECTED_MODEL_ERROR);
    }

    private static Rule reject(
            String id, Predicate<ExecutionEvent> condition, Code code, Object... parameters) {
        return new Rule(
                id,
                List.of(code, List.of(parameters)),
                events -> events.stream().filter(condition).map(e -> at(code, e)).toList());
    }

    /** Elapsed time between the first and last observations, including gaps between calls. */
    public static Rule maxDuration(String id, Duration limit) {
        if (limit.isNegative()) throw new IllegalArgumentException("Negative duration limit");
        return new Rule(
                id,
                List.of("maxDuration", limit.toString()),
                events -> {
                    if (events.isEmpty()) return List.of(unavailable(NO_OBSERVATIONS, null));
                    var start = events.getFirst().timestamp();
                    var previous = start;
                    ExecutionEvent firstBreach = null;
                    for (var event : events) {
                        if (event.timestamp().isBefore(previous))
                            return List.of(unavailable(CLOCK_REVERSED, event));
                        // A later clock reversal invalidates even an earlier apparent breach.
                        if (firstBreach == null
                                && Duration.between(start, event.timestamp()).compareTo(limit) > 0)
                            firstBreach = event;
                        previous = event.timestamp();
                    }
                    return firstBreach == null
                            ? List.of()
                            : List.of(at(DURATION_EXCEEDED, firstBreach));
                });
    }

    public static Rule arguments(String id, String tool, String schema) {
        return arguments(id, tool, "", schema);
    }

    /** Validate a required JSON Pointer on each call of the named tool. */
    public static Rule arguments(String id, String tool, String pointer, String schema) {
        return schemaRule(id, tool, tool(tool).matches, pointer, schema, ARGUMENT_SCHEMA_VIOLATION);
    }

    public static Rule output(String id, String schema) {
        return output(id, "", schema);
    }

    /** Only an explicit FINAL_OUTPUT represents application output. */
    public static Rule output(String id, String pointer, String schema) {
        return schemaRule(
                id, "", e -> e.kind() == FINAL_OUTPUT, pointer, schema, OUTPUT_SCHEMA_VIOLATION);
    }

    private static Rule schemaRule(
            String id,
            String tool,
            Predicate<ExecutionEvent> applies,
            String pointer,
            String schema,
            Code violation) {
        var validator = new ContractSchema(pointer, schema);
        return new Rule(
                id,
                List.of(violation, tool, pointer, validator.definition()),
                events -> {
                    var findings = new ArrayList<Finding>();
                    boolean found = false;
                    for (var event : events) {
                        if (!applies.test(event)) continue;
                        found = true;
                        switch (validator.check(event.payload())) {
                            case INVALID -> findings.add(at(violation, event));
                            case UNAVAILABLE ->
                                    findings.add(unavailable(INCOMPLETE_PAYLOAD, event));
                            case VALID -> {}
                        }
                    }
                    if (!found && violation == OUTPUT_SCHEMA_VIOLATION)
                        findings.add(unavailable(MISSING_FINAL_OUTPUT, null));
                    return findings;
                });
    }
}
