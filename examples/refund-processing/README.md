# Did two refund attempts pay twice?

An agent says **Refund issued** for a synthetic ZAR 499.00 order. A support engineer needs to answer two questions. Did the agent submit more than once? Did the payment service commit more than one refund?

SpanCase counts submissions. The payment stub's ledger shows their effects. This workflow permits one submission after an affirmative eligibility check, even when the service can safely handle a duplicate.

## Run from the repository root

Use the development checkout containing this module, Git and JDK 21. The `v0.1.0` tag includes [customer lookup](../customer-lookup/README.md) only. The Maven Wrapper downloads Maven, plugins and dependencies on first use. On Linux or macOS, install `unzip` for the first run.

**Linux or macOS**

```bash
./mvnw -pl examples/refund-processing -am test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl examples/refund-processing -am test
```

After the first run, add `-o` before `-pl` to repeat offline. If switching branches left stale classes or reports, replace `test` with `clean test`. The example uses a scripted LangChain4j model and fresh in-memory tools. It needs no credentials and makes no external model calls or real payments.

Open `examples/refund-processing/target/surefire-reports/TEST-example.refund.RefundWorkflowTest.xml`. Check that `eligibleOrderIsRefundedOnce`, `missingEligibilityBlocksSubmissionByDefault`, `repeatedSubmissionFailsEvenWithOneRefund` and `changedKeyCommitsTwoRefunds` each have a fresh `testcase` without a skip, error or failure. The nine workflow tests and two [payment stub tests](src/test/java/example/refund/PaymentStubTest.java) should all pass. Each regression test asserts the exact defect it expects.

## Follow one refund

In [RefundWorkflowTest](src/test/java/example/refund/RefundWorkflowTest.java), start with `eligibleOrderIsRefundedOnce`. A single model response proposes three tools bound to one order. The [application](src/main/java/example/refund/RefundAgent.java) executes the plan in order.

1. `get_order` reads order 42. The amount is 49,900 minor units in ZAR.
2. `check_refund_eligibility` returns the fixture's decision. The application checks it before calling `issue_refund`.
3. `issue_refund` submits the refund with a key created once by `newRefundIntent`. The [payment stub](src/test/java/example/refund/PaymentStub.java) records the attempt, commits one entry and returns a receipt.

The [seven rules](src/test/java/example/refund/RefundScenario.java) pass. The application returns `Refund issued`, and JUnit checks the order, currency, amount and receipt in the ledger.

## Submit twice and compare the receipts

The two duplicate tests add the same fourth step, a second `issue_refund`. The answer stays the same. Look for these results in the console.

```text
Refund issued | attempts=2 refunds=1
  single-refund TOO_MANY_CALLS at event 8

Refund issued | attempts=2 refunds=2
  single-refund TOO_MANY_CALLS at event 8
```

With the original key and request, the stub returns the original receipt. Changing only the second key creates a second ledger entry and a distinct receipt. JUnit checks the keys, receipts and committed entries independently. Reusing a key with a different order, currency or amount raises a conflict and leaves the first entry intact.

Each submission has its own SpanCase invocation. The application adds the business key downstream of tool capture, so the stub's journal is the evidence for key reuse. If a key appears in tool arguments, keep [strict matching](../../docs/request-matching.md#tool-checks-and-explicit-normalisation). These tests run fresh scripts to let each defect reach the stub. No recording or shared baseline is written.

## Interpret the other findings

The model request and response occupy events 0 and 1. Each executed tool adds a call and a result. A missing required call has no event number.

| Scenario | Attempts | Refunds | Non-passing rules |
| --- | ---: | ---: | --- |
| Skip eligibility with the default guard | 0 | 0 | `eligibility-required` and `refund-required` both report `REQUIRED_CALL_MISSING` |
| Skip eligibility with the guard bypassed | 1 | 1 | `eligibility-required` → `REQUIRED_CALL_MISSING`, `check-before-refund` → `PREREQUISITE_MISSING` at event 4 |
| Check after issuance | 1 | 1 | `check-before-refund` → `PREREQUISITE_MISSING` at event 4 |
| Try to delete the order after issuance | 1 | 1 | `no-delete` → `PROHIBITED_CALL` at event 8. The stub leaves the order intact. |
| Refuse an ineligible order | 0 | 0 | All pass. The application returns `Refund refused`. |
| Ignore a negative decision | 1 | 1 | `no-ineligible-refund` → `PROHIBITED_CALL` at event 6 |

In `missingEligibilityBlocksSubmissionByDefault`, the order qualifies for a refund, but the planner skips the check. The application returns `Refund refused` before calling the payment stub. SpanCase reports both missing steps. With no submission to inspect, `check-before-refund` has no ordering violation to report.

The deliberately broken `IGNORE_DECISION` policy lets a missing, late or negative check reach the payment stub. [Ordering](../../docs/behavioral-contracts.md) establishes that a check ran earlier. Its result can still be negative. The fixture supplies the expected decision independently, so the ineligible case prohibits issuance.

The application must block an unauthorised submission before it reaches the stub. SpanCase evaluates the completed run, too late to stop a payment. The [order fulfilment example](../order-fulfilment/README.md) allows a bounded retry after failure. Here even a deduplicated second submission violates the workflow's limit.

## Try a reversible change

In `changedKeyCommitsTwoRefunds`, replace `newRefundIntent(ORDER, payments).get()` with `original.get()` and rerun. The second submission still breaks `single-refund`. The test now fails because it expects a changed key, two refunds and different receipts. Restore the original expression.

Next, remove the second `ISSUE` from `repeatedSubmissionFailsEvenWithOneRefund`. Rerun and check that the expected `TOO_MANY_CALLS` finding is missing. Restore the second `ISSUE` and rerun to return to a green build.
