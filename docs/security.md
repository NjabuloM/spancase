# Safe use of SpanCase

The [reference workflow](../examples/customer-lookup/README.md) uses synthetic customer data, a local model and a read-only directory stub by default. Its capture settings deliberately retain sufficient evidence for replay. Reassess those permissions before using your own application.

## Control external effects

- Decorate every model and tool used by the agent. Direct HTTP requests, filesystem access, application logs and other side effects outside those boundaries remain possible during replay.
- For offline tests, select recorded model and tool interactions. Missing, corrupt or insufficient recordings fail. There is no live fallback. Restrict network access independently when a job requires isolation.
- Live verification and comparison use stubbed tools by default. Use `Tool.DENY` when no tool may execute. A prohibition contract reports a violation after a call. To use real tools, explicitly configure `Tool.LIVE` and a delegate with appropriate access controls.
- Keep provider tests in a separate, trusted job with explicit opt-in, a controlled account, limits and approved synthetic inputs. A live provider receives the prompt and conversation, including tool results. Never supply provider credentials to untrusted pull requests or code.

## Choose what to retain

Start with metadata-only capture. Opt into individual categories and approved field names only as needed. Identify copies in prompts, assistant requests, nested history and tool results. Use [capture and redaction rules](recording-storage.md#configure-capture) for each representation. Choose safe labels for scenarios, operations, occurrence keys and recording IDs. Use synthetic identifiers throughout.

Keep API keys, authorisation headers and connection secrets out of prompts, arguments, fixture files and command lines. Inject credentials into the provider client through a secret manager. Disable provider request and response logging. Check exceptions and reports emitted by application code, clients, test libraries and CI separately.

SpanCase applies the capture policy before retaining payloads and rechecks recorded evidence under current privacy restrictions. Mandatory detection covers common secret formats. It can miss unfamiliar credentials, personal data and business information. A stricter policy can hide additional evidence in memory. It cannot erase bytes from earlier recordings, backups or Git history.

## Handle incomplete evidence

A captured JSON null is available evidence. An omitted or redacted value is unavailable. A partially retained object can still support a check on a visible sibling. A hidden field cannot establish a replay match or satisfy a rule that needs it. Diff reports gaps separately. Review `NOT_EVALUATED` results before approval and collect a suitable synthetic fixture when necessary. See the [privacy decision](ADR/ADR-007-privacy-and-redaction.md).

## Protect fixtures and CI artifacts

1. Use a trusted, access-controlled fixture root. Treat bundles as data from their publisher. Integrity checks detect inconsistency but do not authenticate a contributor. Review changes to fixture data, rules and the baseline pointer together.
2. Inspect the manifest, every event, external payload and any test logs before sharing. Stage reviewed files by explicit path. Avoid publishing generated fixture directories or complete test reports as public artifacts. The example writes only under its ignored module `target` directory.
3. Keep baseline approval separate from untrusted CI. Use an explicit [candidate review and update](behavioral-diff.md#review-and-promote-a-candidate). Never bypass a failed check by dropping rules or editing a sealed bundle.
4. If a credential is exposed, stop sharing the affected artifacts, revoke or rotate the credential and follow the repository owner's incident response process. Review all retained copies before resuming publication.
