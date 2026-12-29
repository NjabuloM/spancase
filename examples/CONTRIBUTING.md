# Contributing a SpanCase example

Use this checklist in every [EX-02 through EX-06 pull request](../BACKLOG.md#epic-8-executable-examples-and-real-world-scenarios). Check each applicable item and explain any exceptions. Keep the example small enough to copy into a consumer project.

## Set up the module

- [ ] Pick one business question. Use a short lower-case, hyphenated directory under `examples/` and a unique `<module>-example` artifact ID. Register `examples/<module>` in the [root POM](../pom.xml) and add the [catalogue](README.md) entry in the same PR. Include the problem, difficulty, module, principal rule, expected finding and links to the walkthrough and named tests. Indicate which checkout contains the example.
- [ ] Follow the [customer lookup POM](customer-lookup/pom.xml). Inherit the current parent version via `../../pom.xml`, use `${project.version}` for SpanCase, set `maven.install.skip` and `maven.deploy.skip` to `true` and enable Surefire `failIfNoTests`.
- [ ] Put the application in `src/main/java` with only its runtime dependencies. Keep SpanCase and JUnit test-scoped. Use only the integrations you need and public APIs available in 0.1.0. Record missing API support as a separate story. Never import another example or framework test sources.
- [ ] Put scripted models, in-memory tools, rules and JUnit tests in `src/test/java`. Use synthetic inputs and fresh state per test. Keep evidence in `@TempDir` or a unique directory under `target/`. Default runs must work without credentials, live services or real transactions and leave tracked files and shared baselines unchanged.

## Demonstrate the regression

- [ ] Give the passing and regression cases descriptive method names in a `*Test` class. Use stable rule IDs and operation names. Run a fresh local execution for changed decisions, including a new prompt. Use replay to test orchestration against recorded decisions. Explain the distinction when changing prompts.
- [ ] Make the regression a passing JUnit test. For [contract failures](../docs/behavioral-contracts.md), assert the complete set of non-passing rule IDs, their statuses, finding codes and relevant event references. For an application or boundary failure, assert the specific invariant or rejection separately. A setup error or missing observation must never stand in for the expected failure.
- [ ] For extension-driven failures, assert the inner test outcome as in [live verification](../docs/live-verification.md). Keep any external provider test in an explicitly selected, opt-in `*IT` class outside the default build.

## Write and verify the walkthrough

- [ ] Follow the [customer walkthrough](customer-lookup/README.md). Explain the business rule, run from the repository root, show the passing case, introduce one defect, interpret the evidence and restore the working case. Include an optional reversible edit that makes the build fail. Link the application, rule definition and executable test. Identify the model and tools, where to inspect results and what the check cannot guarantee.
- [ ] Give both wrapper commands with the **actual** module path, using `./mvnw -pl examples/<module> -am test` and `.\mvnw.cmd -pl examples/<module> -am test`. For a focused run add `"-Dtest=<TestClass>" "-Dsurefire.failIfNoSpecifiedTests=false"` before `test` so upstream modules can build. Explain first-run downloads and cached offline use.
- [ ] From a clean checkout, run the documented commands with JDK 21 and repeat with `-o` after caching dependencies. Check the fresh `target/surefire-reports/TEST-<fully.qualified.TestClass>.xml` in the module after each run. Confirm both named cases ran without skips, failures or errors. Include the commands and report path in the PR.
- [ ] Check `git status --short` after the run and confirm the full reactor passes on Linux and Windows. Keep generated evidence out of Git.
