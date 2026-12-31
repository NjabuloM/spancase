# Can accounting use the extracted invoice?

The model reads the amount correctly. A mapper formats it for display before handing it to accounting. Both results parse as JSON, but the receiving service requires a number it can add.

| Captured model answer | Application JSON for accounting |
| --- | --- |
| `INV-42\|Example Office\|ZAR\|1499.99` | `{"invoiceNumber":"INV-42","supplier":"Example Office","currency":"ZAR","total":1499.99}` |
| `INV-42\|Example Office\|ZAR\|1499.99` | `{"invoiceNumber":"INV-42","supplier":"Example Office","currency":"ZAR","total":"R1,499.99"}` |

## Run from the repository root

Use JDK 21 and a development checkout containing `examples/invoice-extraction`. The module was added after `v0.1.0`. The first run may download Maven, plugins and dependencies. The second runs offline from the cache. The model is a local stub and the example never contacts an accounting service.

On Linux or macOS, install `unzip` before the first run so the wrapper can extract the Maven ZIP matching the pinned checksum.

```sh
./mvnw -pl examples/invoice-extraction -am test
./mvnw -o -pl examples/invoice-extraction -am test
```

In PowerShell run

```powershell
.\mvnw.cmd -pl examples/invoice-extraction -am test
.\mvnw.cmd -o -pl examples/invoice-extraction -am test
```

To run only the nine workflow cases, insert `"-Dtest=InvoiceWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false"` before `test`. All nine should pass. Inspect the console or `examples/invoice-extraction/target/surefire-reports/TEST-example.invoice.InvoiceWorkflowTest.xml` for the synthetic model answer, mapped JSON and findings. Each scenario records into a fresh JUnit temporary directory.

## Follow one invoice

1. The [extractor](src/main/java/example/invoice/InvoiceExtractor.java) asks a LangChain4j model for four fields from a synthetic invoice. It parses the amount as a `BigDecimal` and serialises the mapped object. The default mapper preserves the amount.
2. [InvoiceScenario](src/test/java/example/invoice/InvoiceScenario.java) checks the captured model response on every run. It parses the actual application JSON, preserving numbers and strings, then calls `ScenarioOutput.submit` after the last interaction. A single `Payload.Scalar` containing JSON text would represent a string. A `Payload.ObjectValue` lets the rules inspect the fields.
3. The [Draft 2020-12 schema](src/test/resources/invoice.schema.json) requires non-empty invoice and supplier strings, currency `ZAR` and a non-negative numeric total. This currency restriction belongs to this example. The second [output rule](../../docs/behavioral-contracts.md#choose-the-evidence-for-a-schema) selects `/total` and reuses the schema for that property.
4. In [the formatted-total case](src/test/java/example/invoice/InvoiceWorkflowTest.java#L32) the mapper changes only the amount's representation. The unchanged model response occurs at event 1. Both rules report `OUTPUT_SCHEMA_VIOLATION` at event 2, the application's `FINAL_OUTPUT`.

## Read the evidence

| Mapping or submission | `invoice-schema` | `invoice-total` | Evidence |
| --- | --- | --- | --- |
| Original fields | PASSED | PASSED | Exact amount matches |
| Drop `invoiceNumber` | FAILED | PASSED | Required field absent |
| Set `invoiceNumber` to `""` | FAILED | PASSED | Invoice number present but empty |
| Set `supplier` to `""` | FAILED | PASSED | Supplier present but empty |
| Format total as `"R1,499.99"` | FAILED | FAILED | String in place of a number |
| Change currency to `USD` | FAILED | PASSED | Only the full object constrains currency |
| Change total to `-1499.99` | FAILED | FAILED | Below zero |
| Change total to `1499.98` | PASSED | PASSED | Exact amount assertion fails by one cent |
| Omit submission | NOT_EVALUATED | NOT_EVALUATED | Model answered, no final output event |

[InvoiceWorkflowTest](src/test/java/example/invoice/InvoiceWorkflowTest.java) uses the JUnit Platform to launch one fresh [SpanCase scenario](../../docs/junit-scenarios.md) per case. Each expected failure must come from the extension and match both rules' statuses and findings. All schema violations point to event 2.

The schema uses `required` to catch a missing `invoiceNumber`. An empty string still counts as present, so `minLength: 1` catches an empty `invoiceNumber` or `supplier`. The capture policy retains all four fields when supplied. Withholding a field during capture would leave incomplete evidence.

Omitting `submit` leaves only the model request and response. Both rules report `CONTRACT_EVIDENCE_UNAVAILABLE` with gap `MISSING_FINAL_OUTPUT` and no event reference. The extension fails that inner JUnit test by default. The outer test passes only when it observes that failure.

## Check accuracy separately

A total of `1499.98` is a valid non-negative number. The [one-cent regression](src/test/java/example/invoice/InvoiceWorkflowTest.java#L47) checks that the same exact-value assertion used for the correct invoice rejects it. The expected `1499.99` comes from the synthetic source document. For real extraction tests, use independently verified source documents paired with reviewed invoice numbers, suppliers, currencies and amounts. Schema validation alone cannot establish that those values match the source.

## Try a reversible change

In `invoice.schema.json`, remove `, "minimum": 0` from the total definition and rerun. Both rules now accept a negative number. Look for `negativeTotalFailsBothRules` failing because the inner scenario unexpectedly passed. Restore the minimum and rerun to return to nine passing tests.
