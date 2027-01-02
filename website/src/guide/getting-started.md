---
description: Run a Java agent test locally, make a duplicate customer lookup fail a contract and restore the passing test.
---

# Test a customer lookup

A Java agent returns `Example Customer`. Did it look up customer 42 once or
twice? Run the [SpanCase v0.1.0 example](../../../examples/customer-lookup/README.md),
make the agent repeat the call and see which assertion catches it.
The model runs locally and the directory is a stub. You need no API key.

## 1. Run both tests

Install **Git** and **JDK 21**. On Linux and macOS, install **`unzip`** too.
The included Maven Wrapper downloads Maven 3.9.11 on first use. Maven also
downloads plugins and dependencies, so start with network access.

Open a terminal in a directory where you can create a new `spancase` folder.
The clone checks out the release tag. Git's detached HEAD message is expected.

::: code-group

```bash [Linux or macOS]
git clone --branch v0.1.0 --depth 1 https://github.com/NjabuloM/spancase.git
cd spancase
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```powershell [Windows PowerShell]
git clone --branch v0.1.0 --depth 1 https://github.com/NjabuloM/spancase.git
cd spancase
.\mvnw.cmd -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

:::

Look for `Running example.lookup.CustomerWorkflowTest`. The final replay
and test summary should include these lines.

```text
REPLAY  v2 passed offline without model or tool delegates
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
```

**Check the test count even if Maven reports success.** The `-am` flag builds
the upstream modules too. They have no `CustomerWorkflowTest`, so the Surefire
option allows modules with no matching test to continue. A misspelled selector
could also skip the example.

## 2. Make the lookup fail

Open [CustomerWorkflowTest.java](../../../examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java)
in your checkout at
`examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java`.
In `reviewPromptChange()`, find the line immediately after
`InteractionPlan.live().open(store, "verify")`. Replace only
`var model = new LocalModel("42");` with the following line.

```java
var model = new LocalModel("42", "42");
```

### Rerun offline

Save the file. From the repository root, rerun the tests. Now that Maven's
downloads are cached, use `-o` to run offline.

::: code-group

```bash [Linux or macOS]
./mvnw -o -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```powershell [Windows PowerShell]
.\mvnw.cmd -o -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

:::

Expect **one failure** in `reviewPromptChange()`.

```text
one-lookup ==> expected: <PASSED> but was: <FAILED>
[ERROR] Tests run: 2, Failures: 1, Errors: 0, Skipped: 0
```

### Why the second lookup triggers TOO_MANY_CALLS

<ContractResult status="PASSED" /> **Answer.** The model requests two
lookups in one turn. Both return `Example Customer`, so
`assertEquals(NAME, ask(run, REVISED))` still passes.

<ContractResult status="FAILED" /> **Call count.** The next assertion checks
the [scenario rules](../../../examples/customer-lookup/src/test/java/example/lookup/CustomerScenario.java).
The last two arguments below set the minimum and maximum to one call.

```java
count("one-lookup", tool(LOOKUP), 1, 1)
```

The second call breaks `one-lookup`. The other test,
`repeatedLookupFailsTheCountContract()`, stays green because it **expects**
that violation. It checks for `TOO_MANY_CALLS` at event 4, counting from zero.
Both calls have already reached the stub when the rule runs.

## 3. Restore the passing run

Replace the edited line with the original and save.

```java
var model = new LocalModel("42");
```

Run the [offline command](#rerun-offline) again. Confirm **two
tests, zero failures** and the final `REPLAY  v2` line. Keep this run's
`FILES` line for the next step. Each invocation creates a new directory.

## 4. Inspect the recording

The path after `FILES` is relative to `examples/customer-lookup/`. Open that
module and follow the printed path, replacing `<id>` below with your run ID.

```text
target/workflows/run-<id>/customer-lookup/
  baseline.json
  recordings/
    v1/
    wrong-id/
    v2/
      manifest.json
      events.jsonl
```

Each recording has its own `manifest.json` and `events.jsonl`. Open the
`v2` manifest and look for `eventCount` of 6. The event file has one JSON
object per line. Find the `TOOL_CALL` for customer 42 and its `TOOL_RESULT`.

**Why does `baseline.json` say `"recordingId":"v2"`?** Follow the decisions
in the successful run.

1. **Approve.** Recording `v1` creates a candidate. `store.update("v1", RULES)`
   selects it for replay.
2. **Compare.** <DiffLabel>Prompt changed</DiffLabel> Both model requests
   include the revised prompt. The diff reports `MODEL_REQUEST_DRIFT`
   while all six contracts pass.
   Comparing leaves `v1` selected.
3. **Reject.** The `wrong-id` candidate requests customer 43. The
   `correct-customer` rule rejects that argument during approval. The
   `REJECT` line confirms that `v1` is still selected.
4. **Update.** The test records and compares `v2` with the correct ID.
   Only `store.update("v2", RULES)` moves the baseline to `v2`. Replay
   then uses the saved responses without calling the model or directory.

::: details What can a contract report?
<ContractResult status="PASSED" /> The execution satisfied the rule.

<ContractResult status="FAILED" /> The rule found a violation.

<ContractResult status="SKIPPED" /> The rule was intentionally skipped.

<ContractResult status="NOT_EVALUATED" /> Required evidence was unavailable, for example a redacted argument.
:::

**A diff describes a change. A contract decides whether a rule passed.**
The revised prompt changed two requests without breaking a rule. The duplicate
lookup returned the same name but broke the one-call rule. See
[comparing runs](../../../docs/behavioral-diff.md) for how to read both results.

## Troubleshooting

- **Wrong Java version.** Run `./mvnw -version` or `.\mvnw.cmd -version`.
  Point `JAVA_HOME` at JDK 21 and put its `bin` directory first on `PATH`.
  Open a new terminal and check again.
- **Wrapper or module missing.** Return to the cloned repository root.
  It contains `pom.xml`, `mvnw`, `mvnw.cmd` and `examples/`.
- **Empty cache.** Connect to the network and repeat the Maven command
  without `-o`. Retry offline after it succeeds.
- **Missing `unzip`.** On Linux or macOS, install `unzip` before retrying.
  Without it the wrapper can download a tarball instead of the ZIP whose
  checksum the release pins. Keep checksum verification enabled.

## Use SpanCase in your project

The example builds its dependencies from source. For a separate Maven project,
first inspect or save any recordings you want to keep. The `clean` phase
removes the example's `target/` directory.

From the restored **v0.1.0 checkout**, install the parent and three libraries
in your local Maven repository. This step can download additional build plugins.

::: code-group

```bash [Linux or macOS]
./mvnw clean install
```

```powershell [Windows PowerShell]
.\mvnw.cmd clean install
```

:::

The [release installation instructions](../../../docs/releases/0.1.0.md#installation-and-coordinates)
use locally built artifacts. This setup does not require SpanCase on Maven Central.
The release targets a synchronous, sequential LangChain4j agent with JDK 21,
LangChain4j 1.25.0, JUnit Jupiter 5.14.3 and Maven Surefire 3.5.4.

Add these integrations inside `<dependencies>` in **your project's** `pom.xml`.
Both bring in `spancase-core` transitively.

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

Start with one stubbed tool and a count rule. Then add an
[argument contract](../../../docs/behavioral-contracts.md#check-the-customer-lookup)
like `correct-customer` to catch a single call with the wrong ID.
Capture only the arguments you need and review the recording before
[approving a baseline](../../../docs/junit-scenarios.md#approve-a-baseline).

## Optional provider test

The steps above run without a provider. The separate
[external model walkthrough](../../../examples/customer-lookup/README.md#verify-with-an-external-model)
requires explicit opt-in, `OPENAI_API_KEY` and `SPANCASE_OPENAI_MODEL`.
It sends the synthetic question, tool definition and conversation including
stub results to OpenAI over HTTPS. **Provider charges may apply.** Only run it
with permission and keep credentials out of source control.

[Back to SpanCase](../index.md)
