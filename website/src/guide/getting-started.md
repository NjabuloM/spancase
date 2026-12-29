# Test a customer lookup

An agent can return the right customer name and still call the directory twice.
The SpanCase example checks both the answer and the number of tool calls.
It uses a local model and a stubbed directory, so you can run it without an API key.

## Run the example

Use Git and JDK 21. On Linux or macOS, also install `unzip` for the Maven Wrapper.
From the root of the [v0.1.0 source release](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0), run the command for your shell.

::: code-group

```bash [Linux or macOS]
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

```powershell [Windows PowerShell]
.\mvnw.cmd -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

:::

## Read the rule

The `one-lookup` rule sets both the minimum and maximum number of calls to one.

```java
count("one-lookup", tool(LOOKUP), 1, 1)
```

The duplicate lookup test passes when SpanCase reports `TOO_MANY_CALLS` for
this rule. That finding shows the test caught the extra call.

## Interpret the results

<ContractResult status="PASSED" /> <DiffLabel>Prompt changed</DiffLabel>

The revised prompt changes the model requests. All six rules still pass.
The comparison describes what changed. Each contract reports its own result.

| Contract result | Meaning |
| --- | --- |
| <ContractResult status="PASSED" /> | The execution satisfied the rule. |
| <ContractResult status="FAILED" /> | The rule found a violation, such as an extra lookup. |
| <ContractResult status="SKIPPED" /> | The rule was intentionally skipped. |
| <ContractResult status="NOT_EVALUATED" /> | Required evidence was missing, such as a redacted argument. |

[Follow the full customer lookup walkthrough](https://github.com/NjabuloM/spancase/blob/v0.1.0/examples/customer-lookup/README.md)

[Back to SpanCase](../index.md)
