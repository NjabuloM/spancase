# SpanCase

**Agent Testing for Java. Record. Replay. Verify.**

SpanCase is a Java-first agent testing framework for deterministic replay, executable behavioural contracts and regression analysis. OpenTelemetry interoperability is optional.

Core provides an immutable [execution event model](docs/ADR/ADR-001-execution-event-model.md), [recording storage and validation](docs/recording-storage.md), [request matching with drift reports](docs/request-matching.md) and [behavioural contracts](docs/behavioral-contracts.md). The LangChain4j adapter supports [capture](docs/langchain4j-capture.md) and [offline replay](docs/deterministic-replay.md) of sequential, non-streaming model and tool interactions. See the [specification](SPECIFICATION.md) and [backlog](BACKLOG.md) for details. The [framework interception spike](spikes/framework-interception/README.md) runs separately from the main build.

**Latest stable release — [SpanCase 0.1.0](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0).** The [release notes](docs/releases/0.1.0.md) cover Maven coordinates, compatibility and migration. Development on `main` uses `0.2.0-SNAPSHOT`. Both versions write recording schema `1.1.0`.

## Quick start

Start with customer lookup or use the [examples catalogue](examples/README.md) to find a test by the behaviour you want to check.

For the stable walkthrough, start from the released tag in a new directory.

```sh
git clone --branch v0.1.0 --depth 1 https://github.com/NjabuloM/spancase.git spancase-0.1.0
cd spancase-0.1.0
```

To try the development build, use your checkout of `main` and skip the clone above.

Run the [customer lookup workflow](examples/customer-lookup/README.md) from the repository root with Git and JDK 21. It records a synthetic conversation, replays it offline and checks a changed prompt against the approved baseline. The default run uses a deterministic local model and a stubbed directory. No API key is needed.

**Linux or macOS**

Make sure `unzip` is available on the first run. The Maven Wrapper uses it to extract the ZIP archive whose checksum is pinned in this repository.

```bash
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The first run downloads Maven and any missing dependencies. Once cached, add `-o` before `-pl` to run Maven offline. Look for these lines in the build output.

```text
RECORD  v1 saved as a candidate
APPROVE Explicitly selected v1 as the first baseline
REPLAY  v1 passed offline without model or tool delegates
VERIFY  Revised prompt passed with a local model and stubbed tool
DIFF    MODEL_REQUEST_DRIFT with all contracts passing
REJECT  Wrong customer ID blocked, v1 still selected
UPDATE  Explicitly approved the reviewed v2 candidate
REPLAY  v2 passed offline without model or tool delegates
```

**Why the build passes** — The revised prompt changes both model requests while preserving the lookup rules. A separate candidate requests the wrong customer. The test checks that SpanCase rejects that update and keeps the original baseline. Each run gets a fresh directory under `examples/customer-lookup/target/workflows/`.

See the [example walkthrough](examples/customer-lookup/README.md) for file inspection, external provider opt-in and Maven integration. Read the [architecture](docs/architecture.md) and [security guide](docs/security.md) before adapting it to your own data.

## Catch a replay mismatch

The [offline regression test](spancase-langchain4j/src/test/java/dev/spancase/langchain4j/ReferenceAgentTest.java) changes the customer ID after the recorded model has made its decision. The test checks for `REPLAY_TOOL_MISMATCH` before the tool returns another customer's data.

Replay runs the Java orchestration and request matching again. Model decisions and tool results come from the recording, so replay cannot predict how a live model would answer a changed prompt. The adapter supports sequential, non-streaming calls. Inspect the [six-event example](spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl) or read the [offline replay guide](docs/deterministic-replay.md).

## Check agent behaviour

The [customer lookup contracts](docs/behavioral-contracts.md#check-the-customer-lookup) require one approved lookup, validate its customer ID and limit the agent to two model calls. Apply the same Java rules to captured events, a recording or a replay. A check that needs redacted evidence returns `NOT_EVALUATED`. Other checks can still use the available fields.

The [JUnit 5 example](docs/junit-scenarios.md) shows a different regression. The agent returns the correct customer and replay completes, yet JUnit fails because the agent used two model calls on a one-call budget. The guide also covers creating a candidate and explicitly promoting a reviewed baseline.

## Choose model and tool strategies

Use a live model with recorded lookups, replay model decisions with a stub, or deny tool execution entirely. The [strategy guide](docs/interaction-strategies.md) covers all eight combinations and includes a credential-free test command. Real tools require an explicit live strategy and executor.

## Verify a live model

The [live verification example](docs/live-verification.md) accepts two different answers to a read-only customer lookup and catches a prohibited deletion even when the answer looks correct. The demo uses an in-memory provider transport and local tool stubs. A separate opt-in test runs the same checks against OpenAI.

## Compare with an approved baseline

The [behavioural diff example](docs/behavioral-diff.md) reports a changed customer ID and a missing model turn separately from contract failures. The guide shows how to review and explicitly promote a sealed candidate.

## Build

Install a JDK (21 or newer) and Git, then run the Maven Wrapper from the repository root. The first run downloads Maven 3.9.11 and build dependencies. The build targets Java 21 and needs no model credentials. Storage tests use temporary Git checkouts and child JVMs.

The checkout determines which version `clean install` writes to your local Maven repository. Use [`v0.1.0`](#quick-start) for stable dependencies or `main` for `0.2.0-SNAPSHOT`. Set all [SpanCase dependencies](examples/customer-lookup/README.md#use-the-example-in-another-maven-project) in your project to the installed version.

| Task | Linux or macOS | Windows PowerShell |
|---|---|---|
| Build and check all modules | `./mvnw verify` | `.\mvnw.cmd verify` |
| Install the parent and libraries locally | `./mvnw clean install` | `.\mvnw.cmd clean install` |
| Apply Java formatting | `./mvnw spotless:apply` | `.\mvnw.cmd spotless:apply` |

[GitHub Actions](.github/workflows/build.yml) runs `clean install` with Java 21 on Linux and Windows for pull requests and pushes to `main`. This includes the Maven Enforcer rules, compilation, tests, packaging and Spotless formatting checks. CI also checks the JAR metadata and builds the example separately against the installed libraries. See the [release checklist](docs/releasing.md). Java sources use UTF-8, LF and Google Java Format's AOSP style.

The full build runs the [customer workflow](examples/customer-lookup/README.md), [captures the reference agent](docs/langchain4j-capture.md#run-the-reference-agent) and independently replays the committed example. CI checks the workflow's JUnit report on both platforms.

## Modules

The [parent POM](pom.xml) manages versions for the `dev.spancase` modules. Each integration depends on core and declares its own framework dependency.

| Module | Responsibility |
|---|---|
| [spancase-core](spancase-core/pom.xml) | Framework-neutral event, recording, replay, contract and behavioural comparison APIs |
| [spancase-langchain4j](spancase-langchain4j/pom.xml) | LangChain4j capture, replay and independent model and tool strategies |
| [spancase-junit-jupiter](spancase-junit-jupiter/pom.xml) | JUnit 5 scenario lifecycle, live verification and reporting |

Keep framework types out of core. Maven Enforcer checks direct and transitive dependencies for integration modules, LangChain4j, Spring, OpenTelemetry and JUnit. Core allows JUnit 5 only in test scope and bans the legacy `junit:junit` dependency in all scopes.

## Licence

SpanCase is licensed under the [Apache License, Version 2.0](LICENSE). The library JARs include the license and [NOTICE](NOTICE).
