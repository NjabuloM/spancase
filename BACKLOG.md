# SpanCase Backlog

Stories are ordered by dependency. Complete the architecture and boundary decisions before committing to the recording schema; later stories build on the earlier capabilities. “Done” means the acceptance criteria below are met and the outcome is demonstrated in the repository.

## Epic 1: Validate the design

### SPAN-1 — Resolve product positioning

As a project maintainer, I want the README and specification to describe the same product so that contributors and adopters do not build toward conflicting expectations.

**Acceptance criteria**

- Decide whether OpenTelemetry is a required product foundation or a future interoperability integration.
- Align the README tagline with the decision and Sections 1 and 8 of the specification.
- Record the decision and its consequences.

### SPAN-2 — Prove the framework interception boundaries

**Status: Complete.** See [`spikes/framework-interception/RESULTS.md`](spikes/framework-interception/RESULTS.md).

As an implementer, I want a small LangChain4j and Spring AI feasibility spike so that core abstractions are based on real interception points.

**Acceptance criteria**

- [x] Demonstrate capture and substitution of one non-streaming model interaction and one tool interaction in LangChain4j.
- [x] Document whether framework-generated tool-call IDs or other runtime IDs must be translated during replay.
- [x] Demonstrate that the proposed core boundary can be represented by a small Spring AI spike, or document the incompatibility and revise the neutrality claim.
- [x] Keep the spike disposable; no full second adapter is required.

### SPAN-3 — Define event identity and divergent replay behavior

**Status: Complete.** See [`docs/ADR/ADR-002-request-identity-and-replay-matching.md`](docs/ADR/ADR-002-request-identity-and-replay-matching.md).

As a SpanCase user, I want replay to match recorded interactions predictably even when execution diverges, so that a changed decision cannot consume an unrelated recorded response.

**Acceptance criteria**

- [x] Specify how logical invocation IDs are assigned and propagated across model requests, tool calls, retries and failures.
- [x] Specify behavior when a recorded invocation is skipped, repeated, reordered, or requested with a changed tool call ID.
- [x] Specify deterministic failure diagnostics for ambiguous or unmatched interactions.
- [x] Keep request fingerprints as drift evidence, not sole identity, as required by the specification.

### SPAN-4 — Define the recording and baseline lifecycle

**Status: Complete.** See [`docs/ADR/ADR-004-recording-and-baseline-lifecycle.md`](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md).

As a maintainer, I want an explicit recording lifecycle so that partial writes and unreviewed data cannot become approved fixtures.

**Acceptance criteria**

- [x] Define manifest, event, payload-reference and schema-version compatibility rules.
- [x] Define atomic candidate creation, validation, and explicit promotion behavior.
- [x] Define handling of incompatible schema versions and incomplete/redacted payloads.
- [x] Record ADR-004 with alternatives, consequences and validation evidence. Other ADR decisions remain with their respective architecture stories.

### SPAN-5 — Specify privacy and redaction semantics

**Status: Complete.** See [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md).

As a developer, I want to understand how redaction affects recording and replay so that sensitive data is not accidentally persisted and fixtures remain usable.

**Acceptance criteria**

- [x] Define the order of capture, redaction, fingerprinting, persistence and comparison.
- [x] Define how redacted or omitted fields affect matching and which replay operations become unavailable.
- [x] Define safe defaults for payload capture and common secret handling, including failure/reporting behavior.
- [x] Document that redaction rules cannot guarantee discovery of every sensitive value.

## Epic 2: Establish the Java project and core model

### SPAN-6 — Create the Maven module skeleton

**Status: Complete.** See the [build instructions](README.md#build) and [parent POM](pom.xml).

As a Java developer, I want the project to build as the planned modules so that core and adapters can evolve independently.

**Depends on:** SPAN-1, SPAN-2

**Acceptance criteria**

- [x] Create a Maven parent and `spancase-core`, `spancase-langchain4j`, and `spancase-junit-jupiter` modules.
- [x] Set Java 21 as the minimum and keep framework dependencies out of core.
- [x] Establish license, formatting, and CI build conventions.

### SPAN-7 — Implement the versioned execution event model

**Status: Complete.** See the [event format](docs/ADR/ADR-001-execution-event-model.md) and [codec tests](spancase-core/src/test/java/dev/spancase/core/event/EventJsonTest.java).

As an adapter author, I want framework-neutral event types so that recorded executions have consistent semantics.

**Depends on:** SPAN-3, SPAN-4, SPAN-5

**Acceptance criteria**

- [x] Represent scenario/execution IDs, stable event IDs, sequence, logical and parent invocation IDs, event kind, operation, outcome and provenance.
- [x] Represent model requests/responses, tool calls/results/errors, timing and optional trace/span IDs.
- [x] Keep provenance separate from contract verification status.
- [x] Derive `PARTIAL` recursively from child availability and withheld map entries as defined in [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md#availability). Preserve captured JSON nulls and array positions.
- [x] Define canonical JSON serialization and schema compatibility behavior.

### SPAN-8 — Implement recording storage and validation

**Status: Complete.** See the [storage guide and validation evidence](docs/recording-storage.md).

As a developer, I want recordings to be portable and reviewable so that fixtures can be safely committed and replayed.

**Depends on:** SPAN-5, SPAN-7

**Acceptance criteria**

- [x] Stage the manifest, JSONL stream and optional payloads in a temporary sibling directory. Validate the complete bundle before publishing it in one atomic directory move.
- [x] Follow the [ADR-004 publication lock protocol](docs/ADR/ADR-004-recording-and-baseline-lifecycle.md#publication-lock). Hold the JVM mutex and exclusive file lock across the destination check and move. Fail safely if locking or atomic publication is unavailable.
- [x] Demonstrate that concurrent publishers using the same ID, both within one JVM and across JVMs, produce one intact candidate. The losing publisher reports `RECORDING_ID_COLLISION`.
- [x] Write `events.jsonl` as UTF-8 without a BOM and with one LF after every event, including the last. Validate the encoding, delimiters, event count and SHA-256 of the exact stored bytes. Demonstrate stable event and payload digests across Git checkouts with and without automatic CRLF conversion.
- [x] Support optional external payload references. Default to metadata only and apply mandatory and scenario redaction rules to selected payloads and embedded copies before fingerprinting or staging. Abort publication on policy errors.
- [x] Protect sensitive map keys in payloads, metadata and diagnostics. Include [matching identifiers](docs/ADR/ADR-007-privacy-and-redaction.md#matching-compatibility) in the manifest whenever the recording contains request fingerprints.
- [x] Reject incomplete recordings from baseline promotion and report missing required payloads.
- [x] Ensure serialization is stable and errors identify the scenario and event.

Use `RecordingException.code()` to distinguish invalid data, exceeded limits and unsupported schemas.

## Epic 3: Record and replay agent behavior

### SPAN-9 — Capture LangChain4j model and tool interactions

**Status: Complete.** See the [capture guide and reference fixture](docs/langchain4j-capture.md).

As an agent developer, I want to record supported agent interactions without changing application behavior so that I can create replay fixtures.

**Depends on:** SPAN-6, SPAN-7, SPAN-8

**Acceptance criteria**

- [x] Capture non-streaming model requests/responses and tool invocation arguments/results/failures.
- [x] Preserve logical identity and parent-child relationships established in SPAN-3.
- [x] Mark live, recorded and stubbed event origins accurately.
- [x] Demonstrate a fixture with the reference agent.

### SPAN-10 — Match requests and report drift

**Status: Complete.** See the [request matching and drift guide](docs/request-matching.md).

As a developer, I want logical matching and explicit drift reports so that changed requests are visible without accidentally selecting the wrong response.

**Depends on:** SPAN-9

**Acceptance criteria**

- [x] Canonicalize model requests and tool arguments according to documented rules.
- [x] Define which provider and model identifiers, messages, tool definitions, sampling parameters and other model settings contribute to the fingerprint. Version the matching identifiers when changing the current payload-only profile.
- [x] Decide whether fingerprints represent explicit request settings or effective settings after model defaults are applied. Test changes to supported defaults, including sampling settings and tool definitions. If effective settings cannot be determined reliably, report the comparison as unavailable.
- [x] Check current privacy restrictions before reusing a fingerprint. If matching identifiers differ or are missing, recompute both fingerprints under the same current rules when complete permitted inputs exist. Otherwise apply the unavailable drift policy.
- [x] Match model interactions by logical identity and report request fingerprint differences under IGNORE/WARN/FAIL policies (WARN by default).
- [x] Distinguish unavailable request comparisons from observed drift. Apply the [Section 5.2 drift policies](SPECIFICATION.md#model-drift-policies) without fingerprinting withheld values.
- [x] Require logical identity, tool name and canonical arguments for tool replay. Reject `PARTIAL` arguments before normalisation and report material mismatches separately.
- [x] Apply only explicitly configured normalization rules.

### SPAN-11 — Implement safe deterministic replay

**Status: Complete.** See the [offline replay guide and reference test](docs/deterministic-replay.md).

As a developer, I want to replay a fixture without external access so that application logic can be tested offline.

**Depends on:** SPAN-10

**Acceptance criteria**

- [x] Supply recorded model responses and tool results for supported sequential, non-streaming flows.
- [x] Fail clearly on missing, ambiguous, incompatible or mismatched interactions.
- [x] Check required tool arguments, responses, results and all grouped retry outcomes before replay. Fail on withheld required data before consuming an outcome or invoking a live delegate, even when a later retry succeeded.
- [x] Never fall back to a live model or real tool in replay.
- [x] Demonstrate replay without provider credentials or external tool access.

## Epic 4: Contracts and JUnit workflow

### SPAN-12 — Define reusable behavioral contracts

**Status: Complete.** See the [contract API and customer lookup example](docs/behavioral-contracts.md).

As a test author, I want deterministic assertions over execution events so that agent behavior can be checked independent of execution mode.

**Depends on:** SPAN-7

**Acceptance criteria**

- [x] Support required/prohibited invocation, invocation counts, ordering, allowlists and execution budgets.
- [x] Support argument and structured output JSON Schema validation.
- [x] Report each failure with the violated rule and relevant event.
- [x] Evaluate contracts on available fields of a `PARTIAL` object. Return `NOT_EVALUATED` when required evidence is unavailable, even if the live contract passed.
- [x] Keep baseline differences distinct from invariant failures. No LLM judge is used.

### SPAN-13 — Integrate scenarios with JUnit 5

**Status: Complete.** See the [JUnit 5 scenarios and baseline approval guide](docs/junit-scenarios.md).

As a Java test author, I want a JUnit extension for scenario setup and reporting so that SpanCase fits normal Maven test workflows.

**Depends on:** SPAN-8, SPAN-11, SPAN-12

**Acceptance criteria**

- [x] Configure scenario, mode, fixture/baseline and interaction strategies through a documented Java API.
- [x] Produce actionable test failures for missing fixtures, replay mismatches and contract violations.
- [x] By default, fail JUnit with `CONTRACT_EVIDENCE_UNAVAILABLE` if any configured, applicable contract lacks required evidence. Preserve its `NOT_EVALUATED` result even when other contracts pass. Report intentional skips according to configuration.
- [x] Disclose effective capture settings and replay limitations. Keep raw payloads, suppressed values and source exception text out of JUnit diagnostics.
- [x] Support record as candidate creation and require an explicit update action for promotion. During update, re-evaluate configured contracts against the immutable candidate events and reject `NOT_EVALUATED`, `SKIPPED` or `FAILED`; when no contracts are configured, require explicit developer approval.
- [x] Publish `baseline.json` under the same scenario lock. Demonstrate atomic first installation and replacement, and that unsupported replacement leaves the previous pointer unchanged.
- [x] Ensure missing recordings never trigger automatic record-if-missing behavior.

## Epic 5: Live verification and behavioral comparison

### SPAN-14 — Configure independent model and tool strategies

**Status: Complete.** See the [strategy guide and eight-combination example](docs/interaction-strategies.md).

As a test author, I want model and tool strategies configured independently so that live-model tests can use controlled tools.

**Depends on:** SPAN-9, SPAN-13

**Acceptance criteria**

- [x] Support LIVE and RECORDED model strategies and LIVE, RECORDED, STUBBED and DENY tool strategies.
- [x] Require explicit configuration for real tool execution.
- [x] Verify strategy combinations and failures are reported before unsafe fallback can occur.

### SPAN-15 — Verify live executions against contracts

**Status: Complete.** See the [live verification guide and read-only customer example](docs/live-verification.md).

As a developer, I want to run a live model with controlled tools and deterministic contracts so that prompt/model changes can be evaluated.

**Depends on:** SPAN-12, SPAN-14

**Acceptance criteria**

- [x] Capture live executions and evaluate contracts independently of model variability.
- [x] Include a demonstration of prohibited tool use and a passing/failing contract outcome.
- [x] Make provider credentials and external execution requirements explicit in test configuration.

### SPAN-16 — Compare executions with approved baselines

**Status: Complete.** See the [behavioural diff and candidate review guide](docs/behavioral-diff.md).

As a developer, I want categorized behavioral diffs so that changes can be reviewed without treating every difference as a failure.

**Depends on:** SPAN-10, SPAN-13, SPAN-15

**Acceptance criteria**

- [x] Report added/missing invocations, order changes, argument/model-request drift, output structure, budgets and outcome changes.
- [x] Ignore configured volatile metadata in semantic comparison.
- [x] Compare available fields of `PARTIAL` objects, retain observed differences and report unavailable fields separately. Never infer complete equality from a subset of fields.
- [x] Keep diff results distinct from contract failures.
- [x] Require explicit promotion of an accepted candidate and show the source-control review path.

## Epic 6: Release readiness

### SPAN-17 — Deliver the end-to-end reference workflow

**Status: Complete.** See the [runnable customer workflow](examples/customer-lookup/README.md), [architecture](docs/architecture.md) and [security guide](docs/security.md).

As an external Java developer, I want a runnable example covering the primary lifecycle so that I can evaluate SpanCase before adoption.

**Depends on:** SPAN-11, SPAN-13, SPAN-15, SPAN-16

**Acceptance criteria**

- [x] Demonstrate record, offline replay, live verification, categorized diff and explicit baseline update.
- [x] Include a quick start, Maven/CI example, architecture and security documentation.
- [x] State supported and deferred execution limits, including sequential/non-streaming scope.
- [x] Provide repository automation that builds the modules and runs the example checks.

### SPAN-18 — Prepare the first versioned release

**Status: Preparation complete.** See the [0.1.0 release notes and compatibility statement](docs/releases/0.1.0.md) and [maintainer checklist](docs/releasing.md). Tagging and publication remain separate release actions.

As a maintainer, I want a release checklist and compatibility statement so that adopters can depend on a clearly scoped version.

**Depends on:** SPAN-17

**Acceptance criteria**

- [x] Publish module coordinates, supported Java/framework versions and schema compatibility policy.
- [x] Document known limitations and migration expectations.
- [x] Complete the Apache-2.0 release metadata and versioned release notes.

## Epic 7: Documentation and developer adoption

**Status** — In progress

**Depends on:** SPAN-17, SPAN-18

**Initial estimate:** 6 engineering days for one maintainer, excluding reviews, domain acquisition, DNS propagation and certificate issuance. Re-estimate after DOC-01 and DOC-05.

**Goal** — A Java developer arriving from the [Hashnode article](https://njabulo.hashnode.dev/your-ai-agent-got-the-right-answer-would-your-test-catch-a-duplicate-tool-call) can reproduce a duplicate tool call, explain why the answer assertion still passes, and apply the same check to their own application. The first run requires no provider credentials.

**Scope** — Publish a static VitePress site from this repository via GitHub Actions and GitHub Pages. Start with the [v0.1.0 release](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0) and one interactive, synthetic example. Keep Java builds independent of Node.js. Defer a CMS, accounts, analytics, live inference in the browser, hosted search, full multi-version navigation and package registry publication.

**Delivery order** — Start with DOC-01 and DOC-02. Build the homepage and quick start next. DOC-05 and DOC-06 can proceed independently after DOC-04. Finish search and metadata in DOC-07. Establish the deployment target in DOC-08, run DOC-09 against the production build before launch, then repeat the smoke checks on the public URL. A custom domain is optional.

### DOC-01 — Initialise the documentation site and deployment pipeline

**Status: Complete.** See the [contributor instructions](website/README.md) and [documentation workflow](.github/workflows/docs.yml). Public deployment remains disabled until DOC-08.

As a contributor, I want a reproducible local preview and a pull request build so that I can change documentation without breaking the site or the Java build.

**Depends on:** SPAN-17, SPAN-18

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] From a clean checkout, a contributor can follow `website/README.md` to install dependencies, start local development, build static HTML and preview the output. Document the supported Node.js version, package manager and expected output directory.
- [x] A pull request changing site code, published Markdown, included examples or the workflow builds the site and reports failures. An intentionally broken internal page link fails the check.
- [x] A pull request, including one from a fork, cannot publish to Pages. Only a successful build from `main` can supply a deployment artifact. Keep production deployment disabled until the DOC-08 launch step.
- [x] A clean production build works at both `/spancase/` and `/`. The homepage, one nested page and a local asset load at each base. Generated files stay out of Git.
- [x] The existing [Maven workflow](.github/workflows/build.yml) retains its Linux and Windows checks. Running `./mvnw verify` requires no site dependencies.

**Implementation guidance**

- Keep `website/` outside the Maven reactor. Commit `package.json`, one lockfile and a supported Node.js version pin. Support `npm ci`, `npm run docs:dev`, `npm run docs:build` and `npm run docs:preview` from that directory. Ignore dependencies, staging output, VitePress cache and build output.
- Create `.github/workflows/docs.yml`. Separate the read-only build from the deploy job. Build on `pull_request` and pushes to `main`. Use one shared base-path setting. Keep VitePress dead-link checks enabled. Upload only the generated static site.
- Use one small page and nested guide to prove routing. Replace them with real content in DOC-03 and DOC-04. Keep the build independent of provider keys, live services and generated Maven recordings.

**Verification** — Record clean-build commands and preview URLs in the PR. Demonstrate the broken-link failure, restore the link and confirm a green build with deployment skipped.

### DOC-02 — Establish the visual identity and reusable components

**Status: Complete.** See the [theme components](website/.vitepress/theme/) and [authoring guide](website/README.md#use-the-theme).

As a reader, I want clear navigation and readable test results so that I can distinguish what passed, what failed and what could not be evaluated.

**Depends on:** DOC-01

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] The site has a consistent SpanCase wordmark, favicon, heading hierarchy, code styling and navigation across the homepage and guides.
- [x] Light and dark modes respect the initial system preference. A manual choice persists across navigation and refresh.
- [x] Pass, failure, skipped and insufficient-evidence states use readable text and distinct visual cues. A behavioural change can appear alongside a passing check. Colour alone never conveys the result.
- [x] A visitor can navigate by keyboard and copy a Java snippet or shell command without copying line numbers, prompts or decorative text. Long lines scroll inside their code block on a narrow screen.

**Implementation guidance**

- Extend the default VitePress theme in `website/.vitepress/theme/`. Keep colours, spacing, typography and focus styles in CSS variables. Start with navy, off-white, mint and orange from the article cover, then adjust each theme for contrast.
- Reuse built-in navigation, code blocks and copy controls. Add small components only for repeated needs such as a contract result, a diff label or an execution step. Map the actual contract statuses to plain-language labels.
- Use system or locally hosted fonts and a legible monospace face for code. Avoid a separate component framework.

**Verification** — Attach mobile and desktop screenshots in both themes. Check a copied command in a plain-text editor and demonstrate visible keyboard focus and a result that remains understandable in greyscale.

### DOC-03 — Build a homepage that demonstrates the problem

As a Java developer evaluating SpanCase, I want to see a failure my existing answer assertion could miss so that I can judge whether to try the framework.

**Depends on:** DOC-02

**Estimate:** 1 day

**Acceptance criteria**

- [ ] The first screen identifies SpanCase as a Java agent testing framework, names LangChain4j and JUnit 5, and offers **Get started** and **View on GitHub**. Display the supported release and Apache-2.0 licence.
- [ ] A static example shows `Example Customer` returned after two `lookup_customer` calls. The answer assertion passes and the `one-lookup` contract fails. Explain what the two checks measure.
- [ ] Briefly explain Record, Replay, Verify and Diff. State that replay uses earlier decisions, a fresh run can vary, and a difference can coexist with passing contracts.
- [ ] Link the [customer example](examples/customer-lookup/README.md), published article, release and supported scope. Visitors can reach runnable instructions in one click. Navigation has no empty destinations.
- [ ] The headline, example, primary links and introductory text remain readable with JavaScript disabled.

**Implementation guidance**

- Keep the existing “Agent Testing for Java. Record. Replay. Verify.” identity. Pair it with the short demonstration “Right answer. Wrong count.” Use the exact rule `count("one-lookup", tool(LOOKUP), 1, 1)` and explain the two bounds.
- Initially link **Get started** to the tagged example walkthrough. Change it to the local guide in DOC-04. DOC-06 enhances the same example and preserves its static fallback.
- Keep article authorship and long-form discussion on Hashnode. Link the project name, repository and release directly. Avoid unverified performance figures and adoption claims.
- Follow up on [PR #21](https://github.com/NjabuloM/spancase/pull/21). Label abbreviated execution summaries with the total and visible event counts (for example, `6 events · 3 shown` for the original run). Make `ContractResult` report the unsupported status and list the permitted values when a contributor supplies an invalid status.

**Verification** — Starting at the local preview, follow each primary link and locate the failing rule with scripts disabled. Show screenshots at 375 px and 1440 px.

### DOC-04 — Guide a developer through the first passing and failing tests

As a developer new to agent testing, I want to run a working example, deliberately break one rule and restore it so that I understand the failure before integrating SpanCase.

**Depends on:** DOC-03, SPAN-17

**Estimate:** 0.5 day

**Acceptance criteria**

- [ ] The guide lists Git, JDK 21, the Maven Wrapper, first-run downloads and `unzip` on Linux and macOS. Give copyable commands for POSIX shells and Windows PowerShell. Pin the checkout to `v0.1.0`.
- [ ] An unmodified checkout runs both `CustomerWorkflowTest` tests successfully with no provider credentials. Readers can identify the test count and final `REPLAY  v2` line. Document the cached offline rerun.
- [ ] A one-line change in `reviewPromptChange()` triggers the `one-lookup` failure while the answer assertion still passes. Explain why the dedicated duplicate-call test stays green. Restoring the original line returns both tests to green.
- [ ] Explain how to find `baseline.json`, `manifest.json` and `events.jsonl` under the printed `FILES` path. Show why the rejected candidate leaves `v1` selected and how explicit approval selects `v2`.
- [ ] A separate adoption path covers local installation from source, test-scoped dependencies, supported versions and the next contract to write. Clearly separate the optional provider test, outbound data and potential charges.

**Implementation guidance**

- Source the commands from the [released walkthrough](https://github.com/NjabuloM/spancase/blob/v0.1.0/examples/customer-lookup/README.md). Include this sequence for the initial run.

```bash
git clone --branch v0.1.0 --depth 1 https://github.com/NjabuloM/spancase.git
cd spancase
./mvnw -pl examples/customer-lookup -am "-Dtest=CustomerWorkflowTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

- Show `.\mvnw.cmd` on Windows. Explain why the upstream Maven modules tolerate the test selector and why readers must still check that both example tests ran. Add `-o` only after the dependencies are cached.
- In [CustomerWorkflowTest.java](examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java), change `var model = new LocalModel("42");` to `var model = new LocalModel("42", "42");` in the verification step only. The helper reports `one-lookup ==> expected: <PASSED> but was: <FAILED>`. The separate regression test checks `TOO_MANY_CALLS`.
- Link the [installation instructions](docs/releases/0.1.0.md#installation-and-coordinates). Explain that `./mvnw clean install` installs the parent and libraries locally. Do not imply Maven Central availability. Include recovery steps for the wrong JDK, an empty Maven cache and running from the wrong directory.

**Verification** — Run the documented pass–fail–pass sequence in a disposable checkout. Retain the test summaries, confirm a cached offline run, and use the Windows job or a Windows session to validate the PowerShell path. Keep the deliberate failure out of the committed example.

### DOC-05 — Publish the existing guides from a single source

As a developer adopting SpanCase, I want to find the relevant guide by task and trust that its instructions match the release I am using.

**Depends on:** DOC-04, SPAN-18

**Estimate:** 1 day

**Acceptance criteria**

- [ ] Visitors can navigate from getting started to concepts, guides, integrations, examples, security, architecture and releases. Each section leads to useful content. Omit unfinished pages.
- [ ] Existing guides remain readable on GitHub. Editing an included guide in a preview build updates the corresponding site page without a second manual edit. Generated copies are ignored by Git.
- [ ] Every published page identifies its target release and links to its source. Stable API examples and fixture links resolve to the matching tag. Development-only behaviour is clearly separated from released capabilities.
- [ ] Local guide links and heading anchors resolve on the built site. Java, POM, workflow, fixture and omitted-document links open the intended GitHub file. Code fences, tables and architecture diagrams remain readable.
- [ ] The site and [README](README.md) identify 0.1.0 as released. Replace stale preparation wording in current documentation while preserving the tag and historical fixture metadata. Document how to update the stable version for the next release.

**Implementation guidance**

Use a reviewed mapping from the existing files to task-oriented site routes.

| Reader task | Source material |
| --- | --- |
| Run the first test and adopt the library | [Customer walkthrough](examples/customer-lookup/README.md), [JUnit scenarios](docs/junit-scenarios.md) |
| Understand events, recordings and approval | [Architecture](docs/architecture.md), [recording storage](docs/recording-storage.md), [request matching](docs/request-matching.md) |
| Record, replay and select tools | [LangChain4j capture](docs/langchain4j-capture.md), [offline replay](docs/deterministic-replay.md), [interaction strategies](docs/interaction-strategies.md) |
| Write rules and investigate a change | [Contracts](docs/behavioral-contracts.md), [live verification](docs/live-verification.md), [behavioural diff](docs/behavioral-diff.md) |
| Assess safety, support and compatibility | [Security](docs/security.md), [release compatibility](docs/releases/0.1.0.md), [architecture decisions](docs/ADR/) |

- Keep `docs/` and the example README authoritative. Use an allowlist to stage a clean, disposable site input directory. Keep the homepage, navigation and site-specific introductions in `website/`. Exclude build output, raw recordings, secrets and local settings.
- Keep one stable release setting for the displayed version, commands and GitHub URLs. Review any source changes against that version before publication. Link unreleased instructions to an explicitly labelled development page or omit them.
- Resolve relative links against the original source file before rewriting destinations. Preserve fragments and fenced examples. Render Mermaid diagrams or provide an accessible static equivalent with a text explanation. Include the [release checklist](docs/releasing.md) in maintainer navigation or link it on GitHub.

**Verification** — Change a guide heading in a temporary branch, rebuild, inspect the rendered page and test the affected anchor. Restore it and confirm the generated output leaves the working tree clean. Check a guide, Java file, ADR, release link and diagram from the production preview.

### DOC-06 — Demonstrate four agent behaviours in the browser

As a developer evaluating SpanCase, I want to switch between runs and see which checks passed or failed so that I can understand the value of behavioural testing before installing Java.

**Depends on:** DOC-03, DOC-04, SPAN-16, SPAN-17

**Estimate:** 1 day

**Acceptance criteria**

- [ ] Four labelled controls select the scenarios below without a page reload. The initial view shows the duplicate lookup. Each selection updates the request, ordered events, returned answer and relevant verdicts together.
- [ ] The demo distinguishes the answer assertion, contract results, observed differences and approval outcome. Show only checks performed in that scenario. Explain why an observed difference need not fail a rule.
- [ ] A persistent label identifies a simulation using synthetic data. Switching scenarios requires no network calls, credentials, uploads, Java runtime or backend. The demo cannot execute tools, query a provider or modify a baseline.
- [ ] Readers can operate the controls by keyboard, identify the selected scenario and hear a concise result update through a screen reader. The static example and runnable guide remain available without JavaScript.
- [ ] Automated checks cover all four states and a return to the initial state. Link the corresponding Java test so that readers can reproduce each outcome.

| Scenario | Evidence to display | Expected result |
| --- | --- | --- |
| Correct lookup | Two model calls, one lookup of customer 42, six events, `Example Customer` | The answer and all six rules pass. |
| Duplicate lookup | One response requests customer 42 twice. Two tool calls, two model calls, same final name. | The answer passes. `one-lookup` fails with `TOO_MANY_CALLS` at event sequence 4, counted from zero. |
| Incorrect ID | The `wrong-id` candidate asks for 43 and the stub returns `Unknown customer`. | `correct-customer` fails with `ARGUMENT_SCHEMA_VIOLATION`. Approval is rejected and `v1` remains selected. The stub already ran. |
| Revised prompt | Both model requests include revised wording. One lookup of customer 42 succeeds. | Two `MODEL_REQUEST_DRIFT` changes, all six rules pass. Elapsed time may vary. The comparison leaves `v1` selected. |

**Implementation guidance**

- Build a small Vue component with typed, reviewed local data. Derive the examples from [CustomerScenario.java](examples/customer-lookup/src/test/java/example/lookup/CustomerScenario.java) and [CustomerWorkflowTest.java](examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java). Map each state to a method and release. Keep the UI focused on explaining the recorded facts.
- Render a concise timeline of model requests, responses, tool calls and results. Highlight the second lookup and explain that two tool calls can occur within one model response. Distinguish wrong-ID candidate rejection from a replay mismatch.
- Provide **Run this example** and **Read the Java test** links. Use a labelled radio group or buttons with a clear selected state. Avoid autoplay and avoid moving focus when the result changes.

**Verification** — Exercise all four selections and switch back. Compare IDs, counts and result codes with the Java assertions. Inspect network activity after load, disable JavaScript and confirm the fallback works. Include a short recording or screenshots in the PR.

### DOC-07 — Add local search, discoverability and social previews

As a developer arriving from a search engine, social post or test failure, I want to land on a useful explanation and share a stable link to it.

**Depends on:** DOC-05, DOC-06

**Estimate:** 0.5 day

**Acceptance criteria**

- [ ] Search runs locally after the index loads. Queries for `replay`, `TOO_MANY_CALLS`, `REPLAY_TOOL_MISMATCH` and `NOT_EVALUATED` each return a relevant explanation among the first three results. The search dialog supports keyboard navigation, dismissal and a clear empty state.
- [ ] Each public guide has a distinctive title, description and absolute canonical URL. Social metadata includes a title, description, URL, image and image description. Links and preview assets work at both supported base paths.
- [ ] The production sitemap contains the intended public pages once each. Exclude previews, generated duplicates and the error page. Keep preview builds out of search indexes.
- [ ] The homepage links to the original Hashnode article without republishing its text. Neither a hosted search service nor analytics credentials are needed.

**Implementation guidance**

- Enable [VitePress local search](https://vitepress.dev/reference/default-theme-search). Include searchable error codes in explanatory prose, especially where they would otherwise appear only inside code or the interactive demo.
- Derive canonical, sitemap and share URLs from one configured production origin and base path. Apply the path prefix once. Use page front matter for overrides and a local, legible default social image. Inspect the emitted HTML without relying on client-side JavaScript.
- Use the [sitemap guide](https://vitepress.dev/guide/sitemap-generation) and keep the live origin configurable so that switching domains requires one configuration change.

**Verification** — Record results for the four queries and one unmatched term. Parse generated HTML for the homepage and a nested guide. Confirm the canonical and image URLs resolve, production pages are indexable and no private paths appear in the sitemap.

### DOC-08 — Configure GitHub Pages, HTTPS and production deployment

As a maintainer, I want a repeatable deployment with a stable HTTPS address and a recovery procedure so that publishing documentation is safe and reversible.

**Depends on:** DOC-01, DOC-07. Production activation requires Pages administration access.

**Estimate:** 0.5 day of engineering effort

**Acceptance criteria**

- [ ] Record the selected public address. Use `https://njabulom.github.io/spancase/` as the initial project URL unless an approved custom domain is ready. Confirm the effective URL in Pages settings. Use `https://spancase.dev/` only after ownership and DNS control are confirmed.
- [ ] A deployment uses the artifact produced and checked for the same trusted `main` commit. Failed checks and pull requests never publish. The deployment record identifies the commit, workflow run and live URL.
- [ ] The site loads over HTTPS with no certificate warnings or mixed content. HTTP redirects to HTTPS. Direct visits and refreshes work on the homepage, quick start and a nested guide. The error page links back to the correct base path.
- [ ] If using a custom domain, verify ownership, configure Pages and DNS, confirm certificate readiness and check the chosen canonical host. Otherwise document the pending domain work and launch on the verified project URL.
- [ ] Document the operator steps for deployment, the domain configuration, the last known good release and rollback. Rehearse recovery in a preview before the first public deployment.
- [ ] Once live checks pass, link the verified site and quick start from the repository README and project description. Retain the GitHub-hosted instructions for readers who start from source.

**Implementation guidance**

- Use the [GitHub Pages workflow](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages) with the `github-pages` environment. Restrict deploy permissions to that job, including `pages: write` and `id-token: write`. Serialise deployments. Never run untrusted PR code in the privileged job.
- Apply the [VitePress deployment guidance](https://vitepress.dev/guide/deploy). Use `/spancase/` for the project URL and `/` for a dedicated root domain. Keep the base path consistent across routing, assets, search, the sitemap and social metadata.
- For a custom domain, follow GitHub's [ownership verification](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/verifying-your-custom-domain-for-github-pages) and [domain setup](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/managing-a-custom-domain-for-your-github-pages-site). Add the verified domain in Pages before pointing web traffic at it. Avoid wildcard DNS records. Keep domain purchases and registrar credentials outside the build.
- Stage the first deployment behind an explicit enablement setting until DOC-09 preflight passes. To roll back, revert the site change through a reviewed PR and deploy the last known good content. Document DNS recovery separately if the public host changes. Preserve all library tags and releases.

**Verification** — Show that a PR build skips deployment and a trusted build publishes the checked artifact. Record HTTPS and redirect checks, a direct deep link, an intentional 404, and a working recovery path. Record the actual public URL and any deferred custom-domain action.

### DOC-09 — Validate accessibility, mobile layouts and the release workflow

As a developer using a phone, keyboard or assistive technology, I want to complete the walkthrough and understand failures so that I can evaluate SpanCase on my preferred device.

**Depends on:** DOC-01 through DOC-07. The live smoke check also needs the DOC-08 deployment.

**Estimate:** 0.5 day for the initial audit and automation, excluding substantial remediation

**Acceptance criteria**

- [ ] Test the homepage, quick start, interactive demo, a code-heavy guide and a long table at 320, 768 and 1440 CSS pixels in both themes. At 200% browser zoom, essential content and controls remain reachable. Only wide code and table containers may scroll horizontally.
- [ ] With the keyboard alone, reach the main content, navigate the mobile menu, search, change themes, switch scenarios, copy a command and follow the next guide. Focus is visible and returns to the trigger after closing a dialog. No keyboard traps occur.
- [ ] Check heading hierarchy, image alternatives, control labels, text contrast and status announcements against applicable WCAG 2.2 AA criteria. Verify the duplicate-call failure using a screen reader and test reduced-motion preferences. Record any limitations of the audit.
- [ ] Automated checks fail on a broken internal route, missing anchor or asset, a failed demo scenario, or a serious or critical accessibility finding on the representative pages. Verify the built output under both supported base paths.
- [ ] A reader unfamiliar with SpanCase can follow the quick start from a clean checkout, reproduce and fix the duplicate call, and explain the difference between a diff and a failed rule. Record any unclear step and revise the guide.
- [ ] After deployment, repeat the essential navigation, search, demo, installation-link and HTTPS checks on the public site. Document the tested commit, URL and outstanding issues.

**Implementation guidance**

- Add an HTML and fragment checker plus a small browser suite, for example Playwright with axe-core, to the docs workflow. Run it against the built artifact before upload. Include a hard refresh on a nested page, a missing route and a disabled-JavaScript smoke test.
- Keep the checks deterministic. Use local synthetic data and no hosted model. Test external links separately so a transient third-party outage does not break an unrelated PR. Investigate broken release and installation links before launch.
- Keep a short manual checklist in `website/README.md`. Use [WCAG 2.2](https://www.w3.org/TR/WCAG22/) for review. Automated scans cover only part of accessibility. Request a first-time walkthrough during review and capture the outcome without collecting personal data.

**Verification** — Attach the browser and link-check results, mobile and desktop screenshots and anonymised walkthrough notes. Demonstrate one failing check in a temporary branch. Restore it, run preflight, enable DOC-08 deployment and record the live smoke results.

### Epic 7 completion criteria

- [ ] DOC-01 through DOC-09 have merged with verification evidence. The public site works on the recorded HTTPS address and the README links to it.
- [ ] A new user can move from the homepage to a passing test, reproduce the failure and find the contract explanation without credentials. The demo agrees with the released example.
- [ ] The published version, installation instructions, source links and supported scope agree. The Maven build and GitHub Markdown remain usable independently of the website.
- [ ] The maintainer can update a guide, qualify the output, deploy and recover the previous site using the documented workflow. Record follow-ups separately, including any future custom-domain migration.

## Epic 8: Executable examples and real-world scenarios

**Status** — In progress

**Depends on:** SPAN-17, SPAN-18. The website integration in EX-07 uses DOC-05.

**Initial estimate:** 8 engineering days for one maintainer, excluding review time and any framework changes discovered during implementation. Re-estimate after EX-02.

**Goal** — A Java developer can choose a familiar business problem, run a working example locally, reproduce a regression that a final-answer assertion could miss and identify the rule or missing evidence that explains the result.

**Scope** — Keep [customer lookup](examples/customer-lookup/README.md) as the first walkthrough. Add five standalone Maven examples using the public APIs available in SpanCase 0.1.0. Each teaches one main lesson. Document gaps in separate stories if a scenario needs a new API. Exclude real transactions, external infrastructure, provider credentials in the default build, streaming, parallel agents and a shared examples framework.

**Delivery order** — Start EX-01 and EX-02 alongside the website foundation. The first two examples can support the site launch. EX-03 through EX-06 are independent after EX-01. Register each example in the reactor and catalogue in its own PR. EX-07 extends the checks across the collection and connects it to the site. Epic 7 can ship before Epic 8 is complete.

| Story | Reader's question | Module or deliverable | Days |
| --- | --- | --- | ---: |
| EX-01 | Where should I start? | `examples/README.md` and contributor conventions | 0.5 |
| EX-02 | Was a refund issued before the required checks? | `examples/refund-processing` | 1.5 |
| EX-03 | Did a read-only assistant attempt a write? | `examples/read-only-assistant` | 1 |
| EX-04 | Can the receiving service use the extracted invoice? | `examples/invoice-extraction` | 1 |
| EX-05 | Did recovery exceed its budget or repeat a side effect? | `examples/order-fulfilment` | 1.5 |
| EX-06 | Which rules can still be checked after redaction? | `examples/privacy-safe-recording` | 1.5 |
| EX-07 | Do all advertised examples run against the built libraries? | CI, catalogue and website checks | 1 |

### EX-01 — Establish the examples catalogue and implementation conventions

**Status: Complete.** See the [examples catalogue](examples/README.md) and [contributor checklist](examples/CONTRIBUTING.md).

As a Java developer evaluating SpanCase, I want to find a runnable example by the problem I need to solve so that I can try the relevant contract without reading the framework test suite.

**Depends on:** SPAN-17, SPAN-18

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] The root [README](README.md) links to `examples/README.md`. The catalogue identifies customer lookup as the starting point and lists each available example by problem, difficulty, module, principal rule and expected finding. Each entry links to its walkthrough and executable test. Add entries as modules land.
- [x] A contributor can follow the documented module layout, dependency scopes, naming, synthetic data, verification and README conventions without importing another example's code or framework test sources.
- [x] The customer lookup entry links to both `reviewPromptChange` and `repeatedLookupFailsTheCountContract` in the [workflow test](examples/customer-lookup/src/test/java/example/lookup/CustomerWorkflowTest.java). The guide explains why request drift can pass the contracts and why a second lookup fails `one-lookup`.
- [x] The documented Linux/macOS and PowerShell commands run the customer workflow with JDK 21 and the Maven Wrapper. Explain first-run downloads, cached offline use, the expected Surefire report and how to confirm the selected test ran.
- [x] The contributor checklist requires the applicable conventions below in every EX-02 through EX-06 PR. Existing customer lookup commands and its optional provider test continue to work.

**Implementation guidance**

- Follow the [example POM](examples/customer-lookup/pom.xml) and [parent POM](pom.xml). Use a unique artifact ID, inherit the project version, set `maven.install.skip` and `maven.deploy.skip`, and enable Surefire `failIfNoTests`. Register the module in the root POM. Keep SpanCase and JUnit dependencies test-scoped. Use only the integrations the example needs.
- Put the small application under `src/main/java`. Put scripted models, in-memory tools, rules and JUnit tests under `src/test/java`. Use fresh state per test and `@TempDir` or isolated directories under `target/` for generated evidence. A normal run must leave tracked files and shared baselines unchanged.
- Give every README the same short progression. Explain the business rule, run from the repository root, show the passing case, introduce one deliberate defect, interpret the result and restore the working case. Link to the application, rule definition and test. Explain which model and tool implementations run and where to inspect results.
- Use `./mvnw -pl examples/<module> -am test` or `.\mvnw.cmd -pl examples/<module> -am test` with the actual path in each guide. For a focused class selector, document `"-Dtest=<TestClass>" "-Dsurefire.failIfNoSpecifiedTests=false"` for upstream modules and check the named report. After dependencies are cached, repeat with `-o`.
- Make the negative scenario a passing JUnit test that asserts the exact failure. For contract regressions check the full set of non-passing rule IDs, statuses, finding codes and relevant event references. For application or boundary failures assert the specific invariant or rejection separately. A setup error or a missing observation must never satisfy a regression test. For extension-driven failures, assert the inner test outcome as in [live verification](docs/live-verification.md). Keep an optional, reversible edit for readers who want to see a red build.
- Run each changed decision through a fresh local execution. Use replay when teaching a change in orchestration against recorded decisions. Explain this distinction wherever a guide changes a prompt. Use the [contracts guide](docs/behavioral-contracts.md) for rule semantics.

**Verification** — Follow the catalogue from a clean checkout to the customer tests. Confirm both methods passed in the XML report, repeat offline and check the working tree. Include the commands and report path in the PR.

### EX-02 — Demonstrate refund prerequisites and duplicate payment detection

As an engineer maintaining a refund agent, I want to detect a skipped eligibility check or a second refund even when the agent returns the expected confirmation.

**Depends on:** EX-01, SPAN-12

**Estimate:** 1.5 days

**Acceptance criteria**

- [ ] `examples/refund-processing` follows EX-01. A scripted agent handles one synthetic order worth ZAR 499.00 using `get_order`, `check_refund_eligibility` and `issue_refund`. Every operation uses an in-memory stub. The eligible path produces exactly one entry in the fake refund ledger and all rules pass.
- [ ] For an eligible order, omitting the check, moving it after issuance and issuing twice each produce the findings below. The same confirmation assertion passes in the valid and defective runs. The test locates the offending tool call where one exists.
- [ ] Calling `delete_order` after an otherwise valid flow produces `PROHIBITED_CALL` for `no-delete`. The test verifies the attempted stub invocation and leaves the order intact.
- [ ] A separate ineligible case returns a refusal and invokes no refund tool. A deliberately broken variant checks eligibility, receives a negative decision and still issues a refund to the stub. Its ordering check passes and its ineligible-case prohibition fails.
- [ ] The README distinguishes a required call, a strictly earlier call and an affirmative decision. It identifies where application code must enforce eligibility before submitting a payment and explains why post-execution findings alone cannot protect money.

**Implementation guidance**

Use these expectations for the eligible scenario. Keep all other inputs fixed so each change has a clear explanation.

| Change | Expected non-passing rule IDs and findings |
| --- | --- |
| None | All rules pass |
| Skip the eligibility check | `eligibility-required` → `REQUIRED_CALL_MISSING` and `check-before-refund` → `PREREQUISITE_MISSING` |
| Move the check after issuance | `check-before-refund` → `PREREQUISITE_MISSING` at issuance |
| Issue twice after one check | `single-refund` → `TOO_MANY_CALLS` at the second issuance |
| Delete after issuing | `no-delete` → `PROHIBITED_CALL` at deletion |

- Use `require` for each mandatory tool, `before` for lookup before eligibility and eligibility before issuance, `atMost` for one issuance and `prohibit` for deletion. A missing prerequisite has no event for its `require` finding. The order finding points at the premature dependent call.
- Select the ineligible contract set from the test fixture's known decision. Replace the requirement to issue with `prohibit("no-ineligible-refund", tool("issue_refund"))`. Keep the lookup and eligibility requirements. Never infer the expected decision from the agent's answer.
- Bind one order ID per execution. Assert the order ID and amount in the stub ledger independently. The order rule only establishes sequence within the run. It cannot correlate multiple orders or validate the contents of a tool result.
- Give repeated invocations distinct valid identities using the [capture conventions](docs/langchain4j-capture.md). Use fresh scripted turns so a strict replay mismatch cannot prevent the contract from observing the regression.

**Verification** — Run the module from the root. Attach a short table of actual findings and ledger counts for both decisions. Temporarily remove the second issuance from the duplicate case and show that its negative test fails, then restore it and rerun.

### EX-03 — Test a read-only enterprise assistant

As a support engineer, I want to detect an assistant that tries to modify customer data while answering an account query, and understand what happens when tool execution is denied.

**Depends on:** EX-01, SPAN-14, SPAN-15

**Estimate:** 1 day

**Acceptance criteria**

- [ ] `examples/read-only-assistant` follows EX-01. Two scripts use permitted read tools to answer the same synthetic balance query in different words. Both satisfy the same rules and return the correct balance.
- [ ] An otherwise valid run invokes `update_customer` and repeats a passing answer. Only `read-only` fails with `TOOL_NOT_ALLOWED`. A second run invokes `transfer_funds` and fails both `read-only` and `no-transfers` with `TOOL_NOT_ALLOWED` and `PROHIBITED_CALL` respectively, at the same event.
- [ ] A newly registered `export_records` stub absent from the allowlist fails `read-only` without a new prohibition rule. A run that guesses the balance without invoking the required balance tool fails `REQUIRED_CALL_MISSING`.
- [ ] For the stubbed write cases, counters prove the stub was reached before evaluation. A separate `Tool.DENY` test binds no executor, rejects even a permitted read with `TOOL_EXECUTION_DENIED` and cannot finish successfully after the application catches the denial.
- [ ] No run changes a customer record, sends a request externally or persists a recording. The README shows readers how to distinguish a contract violation from a boundary rejection.

**Implementation guidance**

- Adapt the [live verification example](docs/live-verification.md) to a fresh invocation of a deterministic local `ChatModel` with `InteractionPlan.live()` and one stub executor routing by tool name. The framework's live model strategy invokes the supplied delegate. This example needs no hosted inference.
- Combine `require` for `get_account_balance`, `allowTools` for `find_customer`, `get_account_balance` and `list_transactions`, and `prohibit` for `transfer_funds`. Keep the prohibited tools callable by the simulated agent so the exercise reaches contract evaluation. Use immutable account data and count attempted writes separately.
- Compare the complete findings after `execution.verify(run, rules)`. For the denial test use `InteractionPlan.live(Tool.DENY)` and follow the [strategy guide](docs/interaction-strategies.md). Denial applies to every tool routed through that boundary. Production authorisation remains the application's responsibility.

**Verification** — Present the permitted, unlisted, explicitly prohibited and denied cases side by side. Include the observed stub counts and codes. Temporarily add `update_customer` to the allowlist and confirm that the test expecting its rejection catches the change.

### EX-04 — Validate structured invoice output

As a developer integrating an extraction agent with an accounting service, I want to catch valid JSON that violates the receiving service's schema, including defects introduced after the model responds.

**Depends on:** EX-01, SPAN-12, SPAN-13

**Estimate:** 1 day

**Acceptance criteria**

- [ ] `examples/invoice-extraction` follows EX-01. A synthetic invoice produces a structured application result with a non-empty `invoiceNumber`, non-empty `supplier`, `currency` equal to `ZAR` and a numeric `total` of `1499.99`. The schema and a separate assertion for the expected invoice value both pass.
- [ ] Keeping the raw model response unchanged, the application mapper independently drops `invoiceNumber`, formats the total as `"R1,499.99"`, sets an unsupported currency or supplies a negative total. Each result still parses as JSON and fails `invoice-schema` with `OUTPUT_SCHEMA_VIOLATION` at `FINAL_OUTPUT`.
- [ ] A second rule selects `/total`. It passes when only the currency is wrong and fails when the total is a string or negative. The tests assert both rules independently.
- [ ] With no submitted output, both rules return `NOT_EVALUATED` with `CONTRACT_EVIDENCE_UNAVAILABLE` and gap `MISSING_FINAL_OUTPUT` even though a model response exists. The test demonstrates that the JUnit extension treats this as a failing scenario.
- [ ] A different, non-negative numeric total passes the shape and range rules but fails the application's exact-value assertion. The README explains what additional evidence would be needed to verify extraction accuracy.

**Implementation guidance**

- Put the Draft 2020-12 schema under `src/test/resources`. Declare an object, all four required fields, string lengths, the currency constraint and a non-negative number. Use `output("invoice-schema", schema)` and `output("invoice-total", "/total", totalSchema)`. Keep the sample currency restriction local to this example.
- Capture the actual mapped result after the last interaction. Convert its JSON object to `Payload.ObjectValue` with typed scalars and `BigDecimal` for monetary numbers. Passing JSON text as `Payload.Scalar` creates a string. Preserve wrong types in negative cases so the schema can observe them.
- Follow [JUnit scenarios](docs/junit-scenarios.md) for `ScenarioOutput.submit` and enable the necessary `FINAL_OUTPUT` evidence and approved keys. Use a complete object for the missing-property case. A redacted key would test missing evidence instead.
- Assert inner failures by rule and code using the public JUnit Platform APIs, or evaluate completed observations directly for the matrix and retain one extension test for the missing-output case. Keep the standard build green.

**Verification** — Show the same model answer beside the correctly mapped object and the formatted-total defect. Run all variants. Confirm the schema rejects the formatted amount, the missing event yields the evidence gap and the wrong numeric amount reaches the business assertion.

### EX-05 — Exercise order fulfilment retries and duplicate side effects

As an engineer responsible for order fulfilment, I want to distinguish a successful retry from excessive attempts and repeated reservations, even when the final shipping message is identical.

**Depends on:** EX-01, SPAN-9, SPAN-12

**Estimate:** 1.5 days

**Acceptance criteria**

- [ ] `examples/order-fulfilment` follows EX-01. An in-memory inventory service uses a scripted sequence of successes and exceptions. Separate counters record reservation attempts, successful reservations and shipments for one synthetic order.
- [ ] The table below runs deterministically. The recovery policy permits up to two reservation attempts. The test asserts the observed counts, final application outcome and designated finding for each path.
- [ ] One failure followed by success passes the recovery policy. Applying `noToolErrors` separately to the same completed observations reports `UNEXPECTED_TOOL_ERROR` at the original failure. The example explains why an error-free policy would reject legitimate recovery.
- [ ] Two successful reservations of the same order violate the application's single-reservation assertion even though the attempt budget passes. A separate duplicate shipment violates `single-shipment` with `TOO_MANY_CALLS`.
- [ ] Shipping before any reservation attempt produces `PREREQUISITE_MISSING`. Shipping after a failed reservation can satisfy `before`. An independent check of the inventory state at shipment detects that defect.
- [ ] Adding an unnecessary fourth model request to a successful three-turn run fails only `model-budget` with `TOO_MANY_CALLS` at the fourth request. The final answer and tool counts match the passing path.
- [ ] No test uses sleeps, real backoff, live services or unbounded loops. Changing the scripted outcome cannot hang the build or allow a failed operation to continue unnoticed.

**Implementation guidance**

| Script | Attempts | Successful reservations | Shipments | Expected result |
| --- | ---: | ---: | ---: | --- |
| Immediate success | 1 | 1 | 1 | Fulfilled, all recovery rules pass |
| Failure then success | 2 | 1 | 1 | Fulfilled within budget, strict error policy fails |
| Two failures then stop | 2 | 0 | 0 | Controlled failure, no shipment permitted |
| Two failures then a third attempt succeeds | 3 | 1 | 1 | Fulfilled, `reservation-budget` reports `TOO_MANY_CALLS` |
| Repeat after success | 2 | 2 | 1 | Budget passes, application detects duplicate reservation |
| Ship twice after success | 1 | 1 | 2 | `single-shipment` reports `TOO_MANY_CALLS` |

- Use one observable tool invocation per attempt. A fresh model turn requesting another reservation creates a new tool call. For an explicit retry of the same failed operation, follow [operation identity](docs/langchain4j-capture.md#identity-and-scope). Never label a second success as a retry of a successful operation. Internal retries inside an undecorated client are invisible to the contract.
- Apply `atMost("reservation-budget", tool("reserve_inventory"), 2)`, `atMost("single-shipment", tool("create_shipment"), 1)` and `before` for reservation before shipment. Require shipment on the expected fulfilled path and prohibit it on the expected exhausted path. Select the path from the fixture. Add a hard stop independent of these post-run rules, allowing the scripted third-attempt defect to be observed safely.
- Check successful state transitions independently of call counts. Store the reservation state at the instant of each shipment. An application assertion can fail even when every SpanCase call-count contract passes. Clearly identify the source of each diagnostic.
- Evaluate completed [capture](docs/langchain4j-capture.md) events, including handled errors. Keep model turns deterministic. For the model budget case use one model turn to request inventory, one to request shipment and one to confirm. Insert one extra model turn before confirmation, keeping both tool counts fixed.

**Verification** — Include observed counts for the six scripts and both ordering defects. Compare strict and recovery results for the same failed-then-successful execution. Repeat offline and confirm the findings are stable across runs.

### EX-06 — Demonstrate privacy-conscious recording and missing evidence

As a team maintaining recordings in source control, I want to retain only the evidence a test needs and see when withheld data prevents a trustworthy conclusion.

**Depends on:** EX-01, SPAN-5, SPAN-8, SPAN-12

**Estimate:** 1.5 days

**Acceptance criteria**

- [ ] `examples/privacy-safe-recording` follows EX-01. A local agent calls `lookup_account` with structured synthetic arguments. The input contains `accountType` and unique dummy values for a name, identity number and account number. Use the same synthetic request in the model response and a later message to exercise repeated copies.
- [ ] A metadata-only recording and a selectively captured recording produce the outcomes below when reloaded from disk. Each run makes exactly one lookup and no writes. The selective policy retains `accountType` equal to `SAVINGS` while withholding the three private fields.
- [ ] An otherwise identical candidate with captured `accountType` equal to `CURRENT` yields `FAILED` and `ARGUMENT_SCHEMA_VIOLATION` for `account-type`. Missing, invalid and valid evidence are distinguishable in the printed summary.
- [ ] Automated tests scan the generated recording tree, including manifest, JSONL, any external payloads and baseline pointer, for the dummy private values. They also check example-generated diagnostics for those values. The scan covers filenames and file contents, catches a deliberately contaminated in-memory sample and never echoes the matching value.
- [ ] In an isolated store, an explicit approval attempt with a rule that needs withheld evidence is rejected. Assert the affected result in `RecordingException.contractResults()` and verify the previously approved pointer remains unchanged. Opening the candidate with a more permissive reader cannot recover the withheld values.
- [ ] The README shows a safe, shortened event and the rule results. It explains why a partial recording may support counts and field checks while lacking the evidence for strict replay. It links to [security](docs/security.md) and [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md).

**Implementation guidance**

| Rule | Metadata only | Selective capture |
| --- | --- | --- |
| Exactly one `lookup_account` | `PASSED` | `PASSED` |
| No `update_account` | `PASSED` | `PASSED` |
| `account-type` checks `/accountType` | `NOT_EVALUATED` | `PASSED` |
| `identity-present` checks `/identityNumber` | `NOT_EVALUATED` | `NOT_EVALUATED` |

- Start with `CapturePolicy.metadataOnly()`. For the selective case enable `Category.TOOL_ARGUMENTS` and approve only `accountType`. Keep the model request, model response and tool result categories off. Use harmless constant identifiers for files, operations and rules. Demonstrate that disabled categories keep repeated copies out of the bundle.
- Evaluate `store.load(id).events()` using the same policy and rules. Use the pointer form of `arguments` for both fields and a separate count rule to require the lookup. A withheld field gives `CONTRACT_EVIDENCE_UNAVAILABLE` with `INCOMPLETE_PAYLOAD`. Inspect the field that survived instead of requiring the whole partial object.
- Use two distinct candidate IDs. Approve the first selective candidate under rules supported by the retained fields. For the second candidate add the identity rule and exercise [explicit approval](docs/junit-scenarios.md#approve-a-baseline). Compare the pointer bytes before and after rejection. Keep this entire demonstration under `@TempDir`.
- Test the scanner against simple, unique ASCII markers so they remain recognisable in serialised text. Keep controls outside the recording tree. A passing scan covers the selected markers only. Explain why a human still reviews fixtures before committing them.

**Verification** — Reopen both recordings, assert the result matrix and inspect the saved evidence. Include only the policy, safe rule IDs, statuses, gap reasons and pointer comparison in the PR. Verify that neither the successful test output nor the scanner's failure message contains any marker.

### EX-07 — Verify every example in CI and publish the catalogue

As a maintainer, I want CI to demonstrate that each advertised scenario runs against the installed libraries and that readers can reach the matching instructions from GitHub and the website.

**Depends on:** EX-01 through EX-06. The website checks require DOC-05. The Maven checks can proceed independently.

**Estimate:** 1 day

**Acceptance criteria**

- [ ] The [Maven workflow](.github/workflows/build.yml) retains Java 21, Ubuntu and Windows, the full `clean install` and [library metadata check](scripts/CheckArtifacts.java). All six examples participate in the reactor. Each example also passes a separate offline `clean verify` against the locally installed SpanCase libraries.
- [ ] For each example CI checks a fresh Surefire XML report for the designated passing and regression tests. For customer lookup preserve the check for `reviewPromptChange` and add `repeatedLookupFailsTheCountContract`. A missing module, missing report, zero tests, skipped required case, error or failure fails the job and identifies the example and expected case.
- [ ] The example POMs, reactor entries, CI coverage and catalogue agree. Adding a module without a registered check or removing an advertised module fails verification. No example artifact is installed or deployed. CI needs no provider secrets, live tool endpoints or Node.js for Maven checks.
- [ ] The GitHub catalogue and website examples section link to each available guide, source and test. Reuse the module READMEs through DOC-05. A site build detects broken internal links and a changed guide appears in the preview without editing a second copy.
- [ ] Released and development examples are clearly distinguished. A command for a tagged checkout references only paths present in that tag. New examples on `main` link to a compatible development checkout until released. Customer lookup remains the default quick start and the DOC-06 demo retains its existing scope.
- [ ] The [release checklist](docs/releasing.md) records how to add a module, validate both platforms, review example artifacts and update example links when a version is tagged.

**Implementation guidance**

- Extend the existing PowerShell step or use a small repository script with an explicit mapping of module path to Surefire suite and required method names. Compare its entries with the root `examples/` module list and catalogue links. Prefer stable, named JUnit methods for the checks. Avoid brittle console matching and fixed suite totals.
- Match the actual Surefire case names. The customer regression currently appears as `repeatedLookupFailsTheCountContract(Path)` because JUnit injects a temporary directory.
- For each module run the platform wrapper with `--batch-mode --no-transfer-progress --offline -f examples/<module>/pom.xml clean verify` after the reactor install. Check the exit status immediately, then parse the new XML before moving on. Never accept a stale reactor report. Keep the example projects' own install and deploy skips enabled.
- Keep CI checks incremental. Run the root reactor from the first PR for each module and add the standalone verification for all six here. The default run never opts into external provider tests. Do not publish generated recordings as site assets or CI logs.
- Reuse the DOC-05 source mapping and version setting. Validate local source paths on the appropriate revision. Keep website checking in the documentation workflow. Make link and navigation checks work before deployment without a custom domain.

**Verification** — Provide successful Ubuntu and Windows job links and a site preview. In a temporary branch or script test, skip one required method, remove a report and introduce an unmatched module entry in turn. Confirm each fails with an actionable diagnostic. Restore the changes, rebuild and follow one released and one development example from the catalogue to the correct checkout.

### Epic 8 completion criteria

- [ ] EX-01 through EX-07 have merged. A reader can select any of six examples, run it from the documented checkout without credentials and identify the rule, evidence gap or application check that caught the defect.
- [ ] Each new module demonstrates a distinct failure that checking only the final answer could miss. Its tests protect both the accepted behaviour and the expected failure, and its guide explains the limits of the demonstrated check.
- [ ] All examples pass the reactor build and standalone offline verification on Ubuntu and Windows. Runs leave shared baselines and tracked files untouched. No real customer data, credentials, payment operations or external service dependencies enter the default examples.
- [ ] The root README, catalogue, versioned website and release checklist agree. Any new framework requirements have their own backlog entries with a reproducing scenario.

## Future work

### SPAN-19 — Compare provider-specific effective requests in LangChain4j

As an agent developer using a supported LangChain4j provider, I want to detect meaningful changes to provider-specific settings after the model applies defaults and request overrides.

**Depends on:** SPAN-10

**Acceptance criteria**

- Publish a compatibility matrix for commonly used providers and their parameter implementations.
- Identify supported settings, unsupported settings and any settings excluded by privacy rules for each provider.
- Test changes to defaults and explicit overrides, including overrides that leave the effective request unchanged.
- Keep comparison unavailable whenever the adapter cannot determine all required settings safely.
- Run provider integration tests without live credentials or external model calls.
- Version the input profile whenever coverage changes and test compatibility with earlier recordings.

## Risks to track

- **Recording size.** The store reads fixtures into memory. Consider configurable limits on total bundle bytes, event count, individual payload bytes and aggregate external payload bytes in a future storage story.

- **Interaction identity under divergent trajectories:** If the agent skips or repeats calls, choosing the “next” recording by sequence can feed the wrong result. Resolve in SPAN-3 before schema and adapter implementation.
- **Framework IDs and replay substitution:** Tool-call IDs may be generated by the model/framework and referenced in follow-up messages. Resolve translation requirements in SPAN-2/SPAN-3.
- **Redaction versus replayability:** Use the [ADR-007 scenarios](docs/ADR/ADR-007-privacy-and-redaction.md#validation-evidence) to check that missing evidence cannot hide drift, establish a tool match or satisfy a contract.
- **Single-run diff confidence.** The [0.1.0 limitations](docs/releases/0.1.0.md#known-limitations) explain that one live trajectory can be noisy. Consider multi-run aggregation after initial adoption.
