# Customer lookup with SpanCase

A local Java agent answers a question about synthetic customer 42. Change the prompt and inspect how SpanCase distinguishes a different request from a broken lookup. The application uses LangChain4j, with all SpanCase dependencies confined to tests.

## Run from the repository root

Use JDK 21 and Git. On Linux or macOS the wrapper also needs `unzip` for the first run.

```bash
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```powershell
.\mvnw.cmd -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The first invocation resolves Maven and dependencies. You can add `-o` once they are cached. The selector lets the upstream modules build without requiring the example test in each of them. Confirm `CustomerWorkflowTest` ran and look for the final `REPLAY  v2` line. If stale build output from another branch interferes, use `clean test` in place of `test`. Cleaning also removes earlier workflow files.

## Follow one run

Read [CustomerLookup](src/main/java/example/lookup/CustomerLookup.java) for the Java application, [CustomerScenario](src/test/java/example/lookup/CustomerScenario.java) for the shared rules and [CustomerWorkflowTest](src/test/java/example/lookup/CustomerWorkflowTest.java) for the operations in order.

| Step | What the example checks |
|---|---|
| Record | A local model requests one lookup. The directory returns a synthetic name. A second model turn incorporates it. Recording creates `v1` and leaves the baseline unset. |
| Approve and replay | An explicit `store.update("v1", RULES)` checks the saved evidence. Strict replay builds the agent with recorded model and tool strategies and no delegates. It checks the answer, all six events and the same contracts. |
| Verify | The revised prompt reaches a fresh model delegate twice with stubbed tools. The default delegate is deterministic Java code. Use the optional provider check below for external inference. |
| Diff | A fresh execution against `v1` reports `MODEL_REQUEST_DRIFT` on both turns because both include the changed prompt. Elapsed time can vary. The six independent contracts still pass. |
| Reject | A separate candidate requests customer 43. Approval fails the `correct-customer` argument rule and `v1` remains selected. |
| Review and update | The example records `v2`, compares that exact candidate against `v1`, explicitly selects `v2` and replays it offline. |

The example prints a `FILES` path relative to this module. Under `target/workflows/run-…/customer-lookup/` inspect `baseline.json` and each `recordings/<id>/manifest.json` and `events.jsonl`. The pointer should select `v2`. Compare the first requests in `v1` and `v2`, then the tool argument in `wrong-id`. Every invocation uses a fresh directory. The example never selects a shared fixture directory.

For a small experiment, edit `REVISED` in `CustomerScenario` to equal `QUESTION` and rerun. The assertion expecting two changed requests will fail. Restore the revised wording to pass again. Replay supplies earlier decisions, so use a fresh model execution to investigate how wording changes affect decisions.

## Verify with an external model

[CustomerLookupIT](src/test/java/example/lookup/CustomerLookupIT.java) checks the revised prompt using the same application, tool stub and contracts through `SpanCaseExtension.verify`. Normal builds exclude this test. It requires outbound HTTPS and a tool-capable OpenAI Chat Completions model. It sends the synthetic question, tool definition and conversation including stub results to OpenAI and may incur charges. Only run it with permission.

The six contracts check tool selection, arguments, call counts and model and tool errors. The model can look up the right customer and still return the wrong name. If your application needs to guarantee the answer, add a deterministic check on the returned value or submit structured output for an [output contract](../../docs/behavioral-contracts.md).

The example gives each lookup a position within its model turn. If the model requests two lookups in one response, the `one-lookup` contract reports `TOO_MANY_CALLS` on the second call. The directory is a stub, so both calls are safe to execute before evaluation.

Supply `OPENAI_API_KEY` through a secret manager and set `SPANCASE_OPENAI_MODEL` in the test process environment. Select the test and explicitly opt in. On Windows replace `./mvnw` with `.\mvnw.cmd`.

```bash
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerLookupIT" "-Dspancase.live=true" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Missing opt-in or credentials stop setup before client construction. There is no scripted fallback. Verification captures only tool arguments with the approved `customerId` key and writes no recording. Check the [security guide](../../docs/security.md) before adapting this to other prompts.

## Use the example in another Maven project

The [module POM](pom.xml) builds directly from this checkout. For a separate project, run `./mvnw clean install` (Windows PowerShell `.\mvnw.cmd clean install`) from the [repository root](../../README.md#build). This installs the parent and libraries locally. The example skips installation and deployment.

- **Stable** — Build from [`v0.1.0`](../../README.md#quick-start) and use the [released coordinates](../../docs/releases/0.1.0.md#installation-and-coordinates) shown below.
- **Development** — Build from `main` and change both SpanCase versions below to `0.2.0-SNAPSHOT`.

Use Java 21, LangChain4j `1.25.0`, JUnit Jupiter `5.14.3` and Maven Surefire `3.5.4` as in the [parent POM](../../pom.xml). Add the integrations to your test dependencies.

```xml
<dependency>
    <groupId>dev.spancase</groupId>
    <artifactId>spancase-langchain4j</artifactId>
    <version>0.1.0</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>dev.spancase</groupId>
    <artifactId>spancase-junit-jupiter</artifactId>
    <version>0.1.0</version>
    <scope>test</scope>
</dependency>
```

Both integrations bring in core. The provider check also uses the test-scoped `langchain4j-open-ai` dependency. Supply your application's model and tool through the decorated boundaries. Pick stable operation names, opt into the minimum required fields, and check your first recording before [explicit approval](../../docs/junit-scenarios.md#approve-a-baseline). Keep approval separate from ordinary CI when using shared fixtures.

## Run in CI

The [GitHub Actions workflow](../../.github/workflows/build.yml) runs `clean install` on Linux and Windows. It then runs `./mvnw -o -f examples/customer-lookup/pom.xml clean verify` or the Windows equivalent against the installed JARs. Both jobs check that the workflow test passed in the Surefire XML report. No provider secrets are needed. The synthetic demo updates only its isolated store. In a consumer repository, commit reviewed fixtures and run [offline replay](../../docs/deterministic-replay.md) on pull requests.

See the [architecture and supported scope](../../docs/architecture.md) for the execution boundaries and deferred features.
