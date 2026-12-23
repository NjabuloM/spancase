# SpanCase

**Agent Testing for Java. Record. Replay. Verify.**

SpanCase is a Java-first agent testing framework for deterministic replay, executable behavioural contracts and regression analysis. OpenTelemetry interoperability is optional.

Core provides an immutable [execution event model](docs/ADR/ADR-001-execution-event-model.md), [recording storage and validation](docs/recording-storage.md) and [request matching with drift reports](docs/request-matching.md). The LangChain4j adapter supports [capture](docs/langchain4j-capture.md) and [offline replay](docs/deterministic-replay.md) of sequential, non-streaming model and tool interactions. Contracts are still planned. See the [specification](SPECIFICATION.md) and [backlog](BACKLOG.md) for details. The [framework interception spike](spikes/framework-interception/README.md) runs separately from the main build.

## Build

Install a JDK (21 or newer) and Git, then run the Maven Wrapper from the repository root. The first run downloads Maven 3.9.11 and build dependencies. The build targets Java 21 and needs no model credentials. Storage tests use temporary Git checkouts and child JVMs.

| Task | Linux or macOS | Windows PowerShell |
|---|---|---|
| Build and check all modules | `./mvnw verify` | `.\mvnw.cmd verify` |
| Apply Java formatting | `./mvnw spotless:apply` | `.\mvnw.cmd spotless:apply` |

[GitHub Actions](.github/workflows/build.yml) runs `verify` with Java 21 on Linux and Windows for pull requests and pushes to `main`. This includes the Maven Enforcer rules, compilation, tests, packaging and Spotless formatting checks. Java sources use UTF-8, LF and Google Java Format's AOSP style.

The build records a [customer lookup agent](docs/langchain4j-capture.md#run-the-reference-agent) with a scripted model and an in-process tool. A separate test replays its [six recorded events](spancase-langchain4j/src/test/resources/fixtures/lookup/recordings/example/events.jsonl) without either delegate and verifies the answer and both model turns.

## Modules

The [parent POM](pom.xml) manages versions for the `dev.spancase` modules. Each integration depends on core and declares its own framework dependency.

| Module | Responsibility |
|---|---|
| [spancase-core](spancase-core/pom.xml) | Framework-neutral event, recording, replay and contract APIs |
| [spancase-langchain4j](spancase-langchain4j/pom.xml) | LangChain4j model and tool capture and replay |
| [spancase-junit-jupiter](spancase-junit-jupiter/pom.xml) | JUnit 5 scenario lifecycle and reporting |

Keep framework types out of core. Maven Enforcer checks direct and transitive dependencies for integration modules, LangChain4j, Spring, OpenTelemetry and JUnit. Core allows JUnit 5 only in test scope and bans the legacy `junit:junit` dependency in all scopes.

## Licence

SpanCase is licensed under the [Apache License, Version 2.0](LICENSE).
