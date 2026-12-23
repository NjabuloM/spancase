# Behavioural contracts

A contract checks one invariant against the observed events of one execution. For example, the customer lookup must use an approved tool and stay within two model calls. The same rules apply to live, stubbed and recorded events. Evaluation reads only its input and never compares against a baseline or calls a model.

## Check the customer lookup

The [reference agent test](../spancase-langchain4j/src/test/java/dev/spancase/langchain4j/ReferenceAgentTest.java) applies this contract set to a captured run, the [committed example](../spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl) and a completed offline replay. Run the full example with `./mvnw verify` or `.\mvnw.cmd verify` on Windows.

```java
import static dev.spancase.core.contract.Contracts.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.event.ExecutionEvent;
import java.util.List;
import java.util.Set;

class CustomerChecks {
    static List<ContractResult> check(List<ExecutionEvent> events) {
        var rules = of(
                require("lookup", tool("lookup_customer")),
                allowTools("approved", Set.of("lookup_customer")),
                atMost("turns", modelCalls(), 2),
                atMost("lookups", toolCalls(), 1),
                arguments("customer-id", "lookup_customer", "/customerId", """
                        {"const":"42"}
                        """),
                noToolErrors("tool-errors"));
        return rules.evaluate(events);
    }
}
```

Pass `capture.events()`, `store.load("example").events()` or `replay.events()` after `replay.verifyComplete()`. A replay mismatch still stops substitution. A contract can also check a valid replay or a new live run whose behaviour differs from the baseline.

## Define rules

[Contracts](../spancase-core/src/main/java/dev/spancase/core/contract/Contracts.java) takes a unique, stable ID for each rule. Choose non-sensitive labels such as `customer-id`. Reuse the set across runs. Supply a complete, ordered stream from one scenario and execution. The evaluator rejects mixed executions and non-increasing sequences. Recording integrity and event pairing remain the responsibility of the recorder and store.

| Rule | Meaning |
|---|---|
| `require(id, calls)` or `prohibit(id, calls)` | At least one matching start or none. A failed invocation still counts. |
| `count(id, calls, min, max)` or `atMost(id, calls, max)` | Inclusive limits. Every retry counts against the budget. Responses and errors never double-count calls. |
| `before(id, first, second)` | Each second call needs a strictly earlier first call. Add `require` separately to demand that the second call occurs. |
| `allowTools(id, names)` | Reject every tool call outside the set. |
| `noToolErrors(id)` or `noModelErrors(id)` | Report every matching failure, including failures followed by successful retries. |
| `maxDuration(id, limit)` | Compare the elapsed time from the first observation to the last with a `java.time.Duration`. Include gaps between calls and count overlapping time once. Empty streams and backward clock readings lack reliable timing evidence. |
| `arguments(id, toolName, schema)` | Check each call to that tool. Add `require` if a missing call should fail. |
| `output(id, schema)` | Check the structured `FINAL_OUTPUT` event supplied by the application. A model response alone gives no evidence of the final application output. |

Use `tool("lookup_customer")` to match a tool name, `operation("lookup")` to match a logical operation, or `toolCalls()` and `modelCalls()` for execution-wide limits. For example, `before("find-first", operation("lookup"), operation("create-ticket"))` checks observed sequence order across the execution.

## Choose the evidence for a schema

Supply a JSON Schema Draft 2020-12 document as a string. SpanCase checks the schema at configuration time with the bundled meta-schema. Use local references such as `#/$defs/id`. External resources are disabled. Validation operates on JSON values, so a string containing JSON remains a string.

By default the rule needs the complete payload. Pass a JSON Pointer before the schema to require just one value, for example `output("country", "/address/country", "{\"const\":\"ZA\"}")`. The same selection works for tool arguments. Array indices retain their original positions. Escape `~` as `~0` and `/` as `~1`.

- A captured field in a `PARTIAL` object can pass or fail even when a sibling is withheld.
- A captured JSON null is a value. A demonstrably absent required field or array index fails the rule.
- A withheld value, a field that could be among suppressed keys, or a selected container with incomplete descendants yields `NOT_EVALUATED`. Evaluation never substitutes redaction markers.
- Always evaluate the evidence being used. A live pass cannot establish that a redacted recording passes.

## Read the results

`evaluate` returns immutable [results](../spancase-core/src/main/java/dev/spancase/core/contract/ContractResult.java) in declaration order. Each result has an ID, a status and ordered findings. A finding includes the rule code and the event sequence and kind when there is an offending event. An absent required call has no event reference. Diagnostics exclude raw payloads, schema values and library error messages.

| Status | Interpretation |
|---|---|
| `PASSED` | The rule holds for all applicable events. |
| `FAILED` | At least one violation was observed. Other attempts with missing evidence retain their own findings. |
| `NOT_EVALUATED` | The rule lacks required evidence. Inspect `CONTRACT_EVIDENCE_UNAVAILABLE` and its gap reason. |
| `SKIPPED` | The caller explicitly used `rule.skipped()`. |

Core returns results to the caller. A test that requires every rule to pass should check for `PASSED` on each result, including rules that could not be evaluated. See [ADR-007](ADR/ADR-007-privacy-and-redaction.md#junit-and-promotion-outcomes) for the JUnit and promotion policies.
