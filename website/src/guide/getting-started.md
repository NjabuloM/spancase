# Test a customer lookup

An agent can return the right customer name and still call the directory twice.
The SpanCase example checks both the answer and the number of tool calls.
It uses a local model and a stubbed directory, so you can run it without an API key.

Start with Git and JDK 21. On Linux or macOS, also install `unzip` for the Maven Wrapper.

[Run the customer lookup walkthrough for v0.1.0](https://github.com/NjabuloM/spancase/blob/v0.1.0/examples/customer-lookup/README.md)

The duplicate lookup test passes when SpanCase reports `TOO_MANY_CALLS` for the
`one-lookup` rule. That finding shows the test caught the extra call.

[Back to SpanCase](../index.md)
