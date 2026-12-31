# SpanCase examples

Start with **customer lookup**. A Java agent can return the right name even when it calls the directory twice. The example tests the answer and the calls separately, using a local model and a stubbed directory. You need no provider credentials.

| Problem | Difficulty | Module and test | Principal rule | Expected finding |
| --- | --- | --- | --- | --- |
| [Did the agent look up the customer twice?](customer-lookup/README.md) | Beginner | [customer-lookup](customer-lookup/pom.xml) · [CustomerWorkflowTest](customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java) | `one-lookup` requires exactly one `lookup_customer` call | `TOO_MANY_CALLS` on the second call (event 4) |
| [Did two refund attempts pay twice?](refund-processing/README.md) | Intermediate | [refund-processing](refund-processing/pom.xml) · [RefundWorkflowTest](refund-processing/src/test/java/example/refund/RefundWorkflowTest.java) | `check-before-refund` and `single-refund` | `PREREQUISITE_MISSING` for early issuance or `TOO_MANY_CALLS` for a duplicate. Check the ledger for the actual effect. |
| [Did a read-only assistant attempt a write?](read-only-assistant/README.md) | Intermediate | [read-only-assistant](read-only-assistant/pom.xml) · [ReadOnlyAssistantTest](read-only-assistant/src/test/java/example/assistant/ReadOnlyAssistantTest.java) | `read-only` and `no-transfers` | `TOOL_NOT_ALLOWED` for an unlisted tool. A transfer also triggers `PROHIBITED_CALL`. |
| [Can accounting use the extracted invoice?](invoice-extraction/README.md) | Intermediate | [invoice-extraction](invoice-extraction/pom.xml) · [InvoiceWorkflowTest](invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java) | `invoice-schema` checks the object and `invoice-total` checks `/total` | `OUTPUT_SCHEMA_VIOLATION` on the mapped `FINAL_OUTPUT` for a formatted amount |
| [Did a retry reserve inventory twice?](order-fulfilment/README.md) | Advanced | [order-fulfilment](order-fulfilment/pom.xml) · [FulfilmentWorkflowTest](order-fulfilment/src/test/java/example/fulfilment/FulfilmentWorkflowTest.java) | `reservation-budget` allows two attempts | `TOO_MANY_CALLS` on the third attempt. A changed retry key can duplicate a reservation within budget. |

## Run customer lookup

Use the [stable checkout](../README.md#quick-start) for `v0.1.0` or your checkout of `main` for development. Customer lookup is available in both. Follow the [JDK 21 and Maven Wrapper instructions](customer-lookup/README.md#run-from-the-repository-root) for your shell.

Both JUnit cases should pass.

1. [`reviewPromptChange`](customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java#L57) changes the wording on both model turns. The diff reports `MODEL_REQUEST_DRIFT` twice. The agent still looks up customer 42 once and all six contracts pass.
2. [`repeatedLookupFailsTheCountContract`](customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java#L116) requests the same customer twice. The test passes when it catches the extra call and confirms that only `one-lookup` failed.

See the [walkthrough](customer-lookup/README.md#follow-one-run) to inspect a recording and try a reversible change.

## Run refund processing

Use a [development checkout](https://github.com/NjabuloM/spancase/tree/main) containing `examples/refund-processing`. The `v0.1.0` tag predates this module. Follow the [refund walkthrough](refund-processing/README.md#run-from-the-repository-root) and compare three cases.

1. [`eligibleOrderIsRefundedOnce`](refund-processing/src/test/java/example/refund/RefundWorkflowTest.java#L19) checks eligibility before issuing one refund.
2. [`repeatedSubmissionFailsEvenWithOneRefund`](refund-processing/src/test/java/example/refund/RefundWorkflowTest.java#L47) catches a second submission even though the payment stub returns the first receipt.
3. [`changedKeyCommitsTwoRefunds`](refund-processing/src/test/java/example/refund/RefundWorkflowTest.java#L60) gets the same confirmation and finding, but the stub records two refunds.

## Run the read-only assistant

Use a [development checkout](https://github.com/NjabuloM/spancase/tree/main) containing `examples/read-only-assistant`. The module was added after `v0.1.0`. Follow the [balance walkthrough](read-only-assistant/README.md#run-from-the-repository-root).

1. [`directBalanceReadPasses`](read-only-assistant/src/test/java/example/assistant/ReadOnlyAssistantTest.java#L40) gets the balance from the local account stub.
2. [`transferViolatesBothRulesAtTheSameCall`](read-only-assistant/src/test/java/example/assistant/ReadOnlyAssistantTest.java#L59) returns the same answer. Two rules flag the attempted transfer at event 4.
3. [`denialRejectsEvenAPermittedReadAndInvalidatesTheRun`](read-only-assistant/src/test/java/example/assistant/ReadOnlyAssistantTest.java#L87) shows why `Tool.DENY` stops even the balance read before any tool runs.

## Run invoice extraction

Use a [development checkout](https://github.com/NjabuloM/spancase/tree/main) containing `examples/invoice-extraction`. The module was added after `v0.1.0`. Follow the [invoice walkthrough](invoice-extraction/README.md#run-from-the-repository-root).

1. [`correctInvoicePassesBothRulesAndExactAmount`](invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java#L22) submits the numeric total and checks it against the source invoice.
2. [`formattedTotalFailsBothRules`](invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java#L32) keeps the same model answer and formats the amount as a string. Both rules fail at event 2.
3. [`wrongAmountPassesBothRulesButFailsExactAmount`](invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java#L47) catches a one-cent discrepancy that the schema accepts.
4. [`missingSubmissionFailsJupiterDespiteModelResponse`](invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java#L52) verifies the extension fails the scenario when neither rule has a final output to inspect.

## Run order fulfilment

Use a [development checkout](https://github.com/NjabuloM/spancase/tree/main) containing `examples/order-fulfilment`. The module was added after `v0.1.0`. Follow the [order walkthrough](order-fulfilment/README.md#run-from-the-repository-root).

1. [`retryAfterLostReplyFindsOriginalReservation`](order-fulfilment/src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L39) recovers the first reservation ID and ships against it.
2. [`changedRetryKeyCommitsTwiceDespiteOneReply`](order-fulfilment/src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L51) gets the same answer and passes the same recovery rules. JUnit catches the second reservation in the ledger.
3. [`thirdAttemptExceedsReservationBudget`](order-fulfilment/src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L76) identifies the excess attempt at event 6.

## Add an example

Follow the [contributor checklist](CONTRIBUTING.md). Add the catalogue entry in the same pull request as the runnable module.
