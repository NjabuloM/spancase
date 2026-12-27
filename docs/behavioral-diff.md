# Compare a run with the approved baseline

Use Diff to review a prompt, model or orchestration change against one approved execution. A change in behaviour may be intentional. JUnit reports differences and evidence gaps separately and applies the usual [contract failure rules](junit-scenarios.md). One comparison cannot establish a trend across many model runs.

## Try a customer lookup

Run the [JUnit regression test](../spancase-junit-jupiter/src/test/java/dev/spancase/junit/jupiter/SpanCaseExtensionTest.java) from the repository root. It uses a local model delegate, stubbed tools and a temporary baseline. No credentials are needed.

```sh
./mvnw -pl spancase-junit-jupiter -am "-Dtest=SpanCaseExtensionTest#diffReportsDriftSeparatelyFromContractFailuresAndNeverPromotes" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

In PowerShell, use `.\mvnw.cmd` in place of `./mvnw`. The new model proposes another customer ID and skips the final model turn. The test checks that JUnit publishes both `ARGUMENT_DRIFT` and `MISSING_INVOCATION`. The first scenario passes its tool health check. The second prohibits the lookup and fails that contract. The outer test checks both outcomes and verifies the original pointer remains unchanged.

## Run a live comparison

Start with an [approved baseline](junit-scenarios.md#approve-a-baseline). Reuse the store, rules, model factory and tool stub from [live verification](live-verification.md#configure-a-test).

```java
@RegisterExtension
static final SpanCaseExtension comparison = SpanCaseExtension.diff(
        store, rules,
        execution -> LangChain4jScenario.builder(execution)
                .liveModel(createModel())
                .stubbedTool(testExecutor)
                .build());
```

Inject `LangChain4jScenario` in the test. Submit structured application output through `ScenarioOutput.submit()` to compare its shape. The extension validates and pins the baseline before constructing the adapter. A missing baseline fails with `BASELINE_MISSING`. The run must reach a live model delegate. An external provider incurs the same data transfer and potential costs as [Verify](live-verification.md#opt-in-to-an-external-provider).

For explicit strategies use `SpanCaseExtension.diff(store, plan, rules, normalization, adapter)`. The default plan uses stubbed tools. Recorded tools require exact replay matching and complete consumption, even in Diff. If they use the baseline, replay and comparison share the same selection. An explicitly named tool fixture supplies tools only. A denied call still invalidates the run.

For standalone Java, complete the application through the same execution.

```java
var normalization = new Normalization(
        Set.of("/timestamp"), Map.of("lookup_customer", Set.of("/nonce")));
var execution = InteractionPlan.live().openDiff(store, "run-2", normalization);
var run = LangChain4jScenario.builder(execution)
        .liveModel(createModel()).stubbedTool(testExecutor).build();
// Invoke the application with the scenario's model and tool decorators.
var result = execution.diff(run, rules);
var changes = result.diff().changes();
var gaps = result.diff().unavailable();
var contracts = result.contracts();
```

Call `diff` once. It finishes and validates the run and evaluates contracts on the same policy-filtered observations. Neither entry point creates a recording or updates the baseline.

## Read the report

JUnit publishes the selected recording in `spancase.baseline`, a summary in `spancase.diff`, individual differences in `spancase.change` and evidence gaps in `spancase.unavailable`. Contract results stay in `spancase.contract`. Sequence numbers locate observations within each execution. Reports omit payload values, dynamic field names and fingerprints.

| Category | What to review |
|---|---|
| `ADDED_INVOCATION`, `MISSING_INVOCATION` | Model and tool attempts, including retries. Replacing a tool removes one call and adds another. |
| `INVOCATION_ORDER` | A shared attempt occurred after a call it previously preceded. Insertions and deletions alone do not count. |
| `ARGUMENT_DRIFT` | Available arguments for the same tool changed. |
| `MODEL_REQUEST_DRIFT` | Visible request fields, provider or model changed. If input profiles differ or privacy rules may have hidden a profile, Diff reports a gap and compares only top-level settings present in both payloads. |
| `OUTPUT_STRUCTURE` | Explicit final output changed keys, array lengths, element shapes or JSON types. Scalar wording is ignored. A one-sided submission signals missing evidence. |
| `EXECUTION_BUDGET` | Compare model and tool counts including retries, and first-to-last elapsed time as in `maxDuration`. A clock reversal or empty stream prevents a duration comparison. |
| `EXECUTION_OUTCOME` | A matched attempt changed between success and failure, or the overall recorded outcome changed. Handled errors remain visible in a completed live run. |

Calls align by [logical address](ADR/ADR-002-request-identity-and-replay-matching.md#logical-interaction-address), including parent, operation, occurrence and attempt. Use stable keys for repetitions that can diverge. Positional repetitions align by index. Generated event, execution, trace and invocation IDs, absolute times, model request IDs and framework message call IDs do not establish drift. Business IDs inside arguments remain significant. [Normalization](request-matching.md) excludes only explicitly named scalar paths. Use `Normalization.NONE` for no additional exclusions.

A `PARTIAL` object can produce both a change and a gap. For example, if country changes and contact details are redacted, the report retains the change and flags incomplete evidence for that event pair. A redacted or omitted correlation ID alone produces only an evidence gap, even if the other request lacks that ID. Compare only retained fields. A suppressed key can make an apparent omission uncertain. Check the [capture policy](recording-storage.md#configure-capture) and use suitable synthetic data when evidence is missing. Zero changes with gaps cannot establish equality.

## Review and promote a candidate

1. [Record a candidate](junit-scenarios.md) under a fresh ID such as `v2`. Live executions can vary, so review the actual sealed candidate before approving it.
2. Call `store.diff("v2", Normalization.NONE)`. Inspect the returned `BehaviorDiff` and review the files locally for sensitive content. The store validates both bundles and applies current privacy rules.
3. If accepted, explicitly call `store.update("v2", rules)` as a separate developer action. This rechecks the contracts on the immutable candidate and publishes the pointer only after approval.
4. Review the new bundle and pointer together in source control. For a synthetic scenario under `fixtures/lookup`, stage just those paths.

```sh
git add -- fixtures/lookup/recordings/v2 fixtures/lookup/baseline.json
git diff --cached -- fixtures/lookup/recordings/v2 fixtures/lookup/baseline.json
```

Keep previous recordings intact. The [core tests](../spancase-core/src/test/java/dev/spancase/core/recording/BehaviorDiffTest.java) exercise both accepted and rejected updates.
