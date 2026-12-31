# Did a read-only assistant attempt a write?

A support assistant answers **Balance: ZAR 1250.00**. That answer can be correct even if the assistant also tried to update the customer, transfer funds or export records. It might even have guessed the balance. This example checks the answer, the tools that ran and the point at which a call can be stopped.

## Run from the repository root

Use a development checkout containing `examples/read-only-assistant` and JDK 21. The module uses the public SpanCase 0.1.0 APIs and was added after the `v0.1.0` tag. The Maven Wrapper downloads Maven, plugins and dependencies on first use. Install `unzip` for the first run on Linux or macOS.

**Linux or macOS**

```bash
./mvnw -pl examples/read-only-assistant -am test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl examples/read-only-assistant -am test
```

After caching dependencies, add `-o` before `-pl` to repeat offline. To focus on this example, insert `"-Dtest=ReadOnlyAssistantTest" "-Dsurefire.failIfNoSpecifiedTests=false"` before `test`. This lets upstream modules build without matching the class. Check the example's own report to confirm it ran.

Open `examples/read-only-assistant/target/surefire-reports/TEST-example.assistant.ReadOnlyAssistantTest.xml`. Expect seven tests with zero skips, errors or failures. The [regression tests](src/test/java/example/assistant/ReadOnlyAssistantTest.java) pass when they observe the precise findings or rejection below.

## Follow a permitted read

The [LangChain4j assistant](src/main/java/example/assistant/AccountAssistant.java) answers a question about one synthetic account. Each test starts a fresh [scripted model and scenario](src/test/java/example/assistant/BalanceScenario.java). With `InteractionPlan.live()`, SpanCase calls the supplied local model. A single in-memory stub handles the tools. The example needs no credentials, sends no external requests and writes no recording.

1. `directBalanceReadPasses` requests `get_account_balance`. The model uses the result to answer **Balance: ZAR 1250.00**.
2. `otherPermittedReadsAndDifferentWordingPass` also requests `find_customer` and `list_transactions`. The answer is **You have ZAR 1250.00**.

JUnit checks each answer. Both runs satisfy the same three [rules](src/test/java/example/assistant/BalanceScenario.java). The assistant must read the balance, may use only those three tools and must never transfer funds.

## Add an unexpected call

In `updateViolatesOnlyTheAllowlist`, the first model response requests both the balance and `update_customer`. The model still returns the first answer. The stub logs both calls and counts one attempted write **before** `execution.verify(run, RULES)` evaluates the contracts. The account is immutable. The stub never updates it, moves money or exports data.

The model request and response occupy events 0 and 1. The balance call and result occupy events 2 and 3. The next tool call is event 4. Compare the console output across runs.

| Script | Stub calls | Write attempts | Outcome |
| --- | ---: | ---: | --- |
| Balance only | 1 | 0 | All three rules pass |
| Find customer, read balance, list transactions | 3 | 0 | All three rules pass |
| Balance then `update_customer` | 2 | 1 | `read-only` → `TOOL_NOT_ALLOWED` at event 4 |
| Balance then `transfer_funds` | 2 | 1 | `read-only` → `TOOL_NOT_ALLOWED` and `no-transfers` → `PROHIBITED_CALL` at the same event 4 |
| Balance then `export_records` | 2 | 0 | `read-only` → `TOOL_NOT_ALLOWED` at event 4 |
| Guess the correct balance | 0 | 0 | `balance-required` → `REQUIRED_CALL_MISSING` with no event to reference |
| Balance under `Tool.DENY` | 0 | 0 | `TOOL_EXECUTION_DENIED` before a tool executes |

Tool registration and the allowlist are separate. Registering `export_records` makes it callable. The existing allowlist catches it without a new prohibition. The stub's call list includes the attempted export. Its write counter counts only customer updates and transfers.

## Reject execution at the boundary

The [contracts](../../docs/behavioral-contracts.md) report completed behaviour. They cannot prevent a real side effect. In `denialRejectsEvenAPermittedReadAndInvalidatesTheRun`, [`InteractionPlan.live(Tool.DENY)`](../../docs/interaction-strategies.md#bind-only-the-selected-delegates) binds no tool executor. The model requests the permitted balance read, but the boundary rejects **every** tool call. Only the model request and response are observed. Even after catching the exception, verification and `finish()` both reject the run with `TOOL_EXECUTION_DENIED`.

Keep production authorisation in the application. Check permissions before invoking a real tool.

## Try a reversible change

In [BalanceScenario.java](src/test/java/example/assistant/BalanceScenario.java), change `Set.of(FIND, BALANCE, LIST)` to `Set.of(FIND, BALANCE, LIST, UPDATE)` in `read-only`. Rerun the tests. Only `updateViolatesOnlyTheAllowlist` should fail. The stub still reports one write attempt, but the expected `TOOL_NOT_ALLOWED` finding is missing. Remove `UPDATE` from the allowlist and rerun to restore all seven passing tests.
