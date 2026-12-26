# Verify live behaviour

Verify runs the configured model and checks the observed interactions with deterministic [contracts](behavioral-contracts.md). The answer can vary. A read-only lookup still has to use the right customer ID, stay within its call budget and avoid deletion.

## Run the credential-free example

From the repository root with JDK 21, use one of the following commands.

**Linux or macOS**

```bash
./mvnw -pl spancase-junit-jupiter -am "-Dtest=SpanCaseExtensionTest#demonstratesLiveVerification" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl spancase-junit-jupiter -am "-Dtest=SpanCaseExtensionTest#demonstratesLiveVerification" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The [test](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/SpanCaseExtensionTest.java) runs a LangChain4j AI Service and the OpenAI client with an [in-memory HTTP transport](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/ScriptedProvider.java). The client receives synthetic responses. The test needs no provider access. Maven may download dependencies on the first build.

```text
VERIFY  PASS  Two different answers satisfied the same lookup contracts
VERIFY  FAIL  Prohibited delete_customer call detected at sequence 4
TOOLS   SAFE  Both tools were local stubs. No records changed.
```

Two runs answer differently after the same lookup. A third returns the original answer but also calls `delete_customer`. The inner JUnit test fails. The outer test passes only if the sole violation is `PROHIBITED_CALL` for the `no-delete` rule at the correct tool event.

## Configure a test

The [customer example](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/CustomerVerification.java) uses a live model with stubbed tools, the default for `SpanCaseExtension.verify`. The following registration assumes a configured `RecordingStore store`, a model factory and a test executor.

```java
@RegisterExtension
static final SpanCaseExtension verification = SpanCaseExtension.verify(
        store,
        Contracts.of(
                count("lookup-once", tool("lookup_customer"), 1, 1),
                prohibit("no-delete", tool("delete_customer")),
                atMost("two-turns", modelCalls(), 2)),
        execution -> LangChain4jScenario.builder(execution)
                .liveModel(createModel())
                .stubbedTool(testExecutor)
                .build());
```

Statically import the rule factories from `dev.spancase.core.contract.Contracts`. Inject `LangChain4jScenario` into the test method and wire its model and tool decorators into the application as in the [strategy guide](interaction-strategies.md#wire-a-junit-scenario). For a different tool strategy, pass an explicit `InteractionPlan` after `store`. Verify requires `Model.LIVE`. Recorded tools still require matching calls and complete fixture consumption.

Contracts run **after** execution. A prohibition reports a violation after the call has occurred. Use stubs for operations with side effects or `Tool.DENY` to reject every tool call at the boundary. A real tool requires explicit `Tool.LIVE` configuration and a live executor.

- The [capture policy](recording-storage.md#configure-capture) controls available evidence. The example retains only tool arguments with the approved field `customerId`. Counts and prohibitions need only metadata.
- JUnit reports `mode=VERIFY`, the selected strategies and each contract result. A run with no model call fails with `LIVE_MODEL_NOT_OBSERVED`. Missing required evidence fails with `CONTRACT_EVIDENCE_UNAVAILABLE` and preserves `NOT_EVALUATED`.
- For standalone use, open the plan once, build the scenario from that execution and call `execution.verify(run.finish(), rules)`. Inspect the returned results, including skips and unavailable evidence. Neither entry point creates a candidate or updates a baseline.

## Opt in to an external provider

The [OpenAI integration test](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/OpenAiVerificationIT.java) uses the same agent, stubs and rules. Normal Maven builds and CI exclude this test. The provider dependency is test-scoped.

External execution sends the synthetic prompt, tool definitions and conversation, including stub results, to OpenAI. It requires outbound HTTPS, an account with access to a tool-capable Chat Completions model and permission to incur usage charges. Use a test account. The client disables request and response logging, sets a 30-second timeout and disables retries.

Inject `OPENAI_API_KEY` through your local secret manager and set `SPANCASE_OPENAI_MODEL` to the model name in the test process environment. Keep the key out of command lines, source files and build logs. Select the integration test and explicitly enable external calls.

**Linux or macOS**

```bash
./mvnw -pl spancase-junit-jupiter -am "-Dspancase.live=true" "-Dtest=OpenAiVerificationIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl spancase-junit-jupiter -am "-Dspancase.live=true" "-Dtest=OpenAiVerificationIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Check that Maven ran `OpenAiVerificationIT`. If the opt-in flag or either setting is missing, setup fails before creating the client. A provider failure or a contract violation fails this test directly. The sample never substitutes a scripted response during an external run.
