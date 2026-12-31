# Did a retry reserve inventory twice?

The agent says **Order shipped**. Inventory received two calls and the agent received one successful reply. How many reservations did the service commit?

Compare the two lost-reply cases in [FulfilmentWorkflowTest](src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L39). Both calls fit the budget. Changing just the retry key leaves a second reservation in the ledger.

## Run from the repository root

Use JDK 21 and a development checkout containing this module. It was added after `v0.1.0`. The first run may download Maven and dependencies. The scripted model and tools run in memory without credentials, live services or delays.

On Linux or macOS, install `unzip` before the first run so the Maven Wrapper uses the ZIP distribution matching the pinned checksum. Then run

```sh
./mvnw -pl examples/order-fulfilment -am test
./mvnw -o -pl examples/order-fulfilment -am test
```

In PowerShell run

```powershell
.\mvnw.cmd -pl examples/order-fulfilment -am test
.\mvnw.cmd -o -pl examples/order-fulfilment -am test
```

The second command runs offline with cached dependencies. For just the workflow cases, insert `"-Dtest=FulfilmentWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false"` before `test`. All 12 workflow tests and the separate [conflicting key test](src/test/java/example/fulfilment/InventoryStubTest.java) should pass in the full module run. The regression tests pass when they detect the expected defect.

## Follow one order

1. The [agent](src/main/java/example/fulfilment/FulfilmentAgent.java) allocates one idempotency key for two notebooks on order `order-42`. The scripted LangChain4j model requests inventory, requests shipment and confirms the result in three turns.
2. The [inventory stub](src/test/java/example/fulfilment/InventoryStub.java) can time out before writing or after committing and losing the reply. The caller sees the same timeout. The ledger snapshot at the error contains zero reservations in the first case and one in the second.
3. The agent retries once with the same key. The service creates the missing reservation or returns the existing ID for the same order, item and quantity. It rejects conflicting reuse. The agent ships against the acknowledged ID. Two failed attempts end the normal workflow with **Reservation unconfirmed** and no shipment.
4. In [the defect](src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L51) the agent supplies a fresh key on the retry. The service treats it as a new intent. JUnit checks key stability and the number of committed reservations independently. Both checks detect the defect even though the shipment references a valid second ID.

[Refund processing](../refund-processing/README.md) permits one submission. Here the [recovery rules](src/test/java/example/fulfilment/FulfilmentScenario.java) allow two `reserve_inventory` attempts and one `create_shipment`. They require a reservation call before shipment, require shipment on fulfilled paths and prohibit shipment when the agent stops without confirmation. Each test runs a fresh script and evaluates the completed events. The agent bounds execution separately at four model turns, two tools per turn and at most three attempts per reservation call, including the deliberate overrun.

## Read the evidence

Look for `Counts` and the rule findings in the console or open `examples/order-fulfilment/target/surefire-reports/TEST-example.fulfilment.FulfilmentWorkflowTest.xml`. Attempts and replies count reservation calls and successful replies received by the caller. Committed counts distinct reservations, including writes whose replies were lost. Exhausting both attempts and blocking an early shipment return **Reservation unconfirmed**. All other cases return **Order shipped**.

| Script | Attempts | Replies | Committed | Shipments | Recovery | Strict error events | Other evidence |
| --- | ---: | ---: | ---: | ---: | --- | --- | --- |
| Immediate success | 1 | 1 | 1 | 1 | Pass | None | Three model requests |
| Fail before commit, retry with same key | 2 | 1 | 1 | 1 | Pass | 3 | Empty ledger at timeout |
| Lose reply, retry with same key | 2 | 1 | 1 | 1 | Pass | 3 | Ship against the first ID |
| Lose reply, retry with new key | 2 | 1 | 2 | 1 | Pass | 3 | Changed key and duplicate reservation |
| Fail twice before commit, stop | 2 | 0 | 0 | 0 | Pass | 3, 5 | Reservation unconfirmed |
| Fail twice, succeed on third attempt | 3 | 1 | 1 | 1 | `reservation-budget` at 6 | 3, 5 | One reservation |
| Submit again after success with new key | 2 | 2 | 2 | 1 | Pass | None | Changed key and two reservation IDs |
| Ship twice | 1 | 1 | 1 | 2 | `single-shipment` at 8 | None | Both shipments reference one reservation |
| Request shipment first, default guard | 0 | 0 | 0 | 0 | Pass | None | Reservation unconfirmed, no tool calls |
| Ship, then reserve with guard disabled | 1 | 1 | 1 | 1 | `reserve-before-ship` at 2 | None | No confirmation at shipment |
| Fail before commit, ship, then reserve | 2 | 1 | 1 | 1 | Pass | 3 | No confirmation at shipment |
| Add a review before confirmation | 1 | 1 | 1 | 1 | Pass | None | Only `model-budget` fails at 10 |

Event numbers start at zero. Each strict entry identifies a `TOOL_ERROR` reported as `UNEXPECTED_TOOL_ERROR` by `noToolErrors` on the same events. Recovery keeps the errors and allows a retry. The reservation and shipment limits report `TOO_MANY_CALLS` on the excess `TOOL_CALL`. The separate three-request model budget reports the same code on the fourth `MODEL_REQUEST`.

Compare the [two ship-first tests](src/test/java/example/fulfilment/FulfilmentWorkflowTest.java#L107). By default, the agent stops before either tool runs. SpanCase captures only `MODEL_REQUEST` and `MODEL_RESPONSE`. With the guard disabled, the same plan executes the shipment and SpanCase reports `PREREQUISITE_MISSING` at event 2.

Even a failed reservation call satisfies [`before`](../../docs/behavioral-contracts.md). JUnit therefore checks the acknowledged ID and the ledger snapshot **at shipment**. A later successful reservation cannot fix either premature shipment.

Each visible attempt crosses the [capture boundary](../../docs/langchain4j-capture.md#identity-and-scope). An explicit retry keeps the invocation ID and increments the attempt number. A fresh model request for the tool gets a new call identity. The application supplies the business key independently. A retry inside an uninstrumented client is invisible to this budget. Passing the budget cannot prove exactly-once processing or prevent a write. Only the local ledger establishes what this stub committed.

## Try a reversible change

In `changedRetryKeyCommitsTwiceDespiteOneReply`, replace `UUID.randomUUID()` with `original.get()` and rerun. The test should fail because it expects a changed key and a duplicate reservation. Look for `Counts[attempts=2, replies=1, committed=1, shipments=1]`. The retry still happened and the strict rule still reports event 3. Restore `UUID.randomUUID()` and rerun to return to green.
