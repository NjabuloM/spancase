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

**Status: Complete.** See the [contributor instructions](website/README.md) and [documentation workflow](.github/workflows/docs.yml). The [Pages launch switch](website/deployment.md) remains off until DOC-09 preflight.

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

**Status: Complete.** See the [homepage](website/src/index.md), [duplicate lookup example](website/.vitepress/theme/Layout.vue) and [preview checks](website/scripts/preview.mjs).

As a Java developer evaluating SpanCase, I want to see a failure my existing answer assertion could miss so that I can judge whether to try the framework.

**Depends on:** DOC-02

**Estimate:** 1 day

**Acceptance criteria**

- [x] The first screen identifies SpanCase as a Java agent testing framework, names LangChain4j and JUnit 5, and offers **Get started** and **View on GitHub**. Display the supported release and Apache-2.0 licence.
- [x] A static example shows `Example Customer` returned after two `lookup_customer` calls. The answer assertion passes and the `one-lookup` contract fails. Explain what the two checks measure.
- [x] Briefly explain Record, Replay, Verify and Diff. State that replay uses earlier decisions, a fresh run can vary, and a difference can coexist with passing contracts.
- [x] Link the [customer example](examples/customer-lookup/README.md), published article, release and supported scope. Visitors can reach runnable instructions in one click. Navigation has no empty destinations.
- [x] The headline, example, primary links and introductory text remain readable with JavaScript disabled.

**Implementation guidance**

- Keep the existing “Agent Testing for Java. Record. Replay. Verify.” identity. Pair it with the short demonstration “Right answer. Wrong count.” Use the exact rule `count("one-lookup", tool(LOOKUP), 1, 1)` and explain the two bounds.
- Initially link **Get started** to the tagged example walkthrough. Change it to the local guide in DOC-04. DOC-06 enhances the same example and preserves its static fallback.
- Keep article authorship and long-form discussion on Hashnode. Link the project name, repository and release directly. Avoid unverified performance figures and adoption claims.
- Follow up on [PR #21](https://github.com/NjabuloM/spancase/pull/21). Label abbreviated execution summaries with the total and visible event counts (for example, `6 events · 3 shown` for the original run). Make `ContractResult` report the unsupported status and list the permitted values when a contributor supplies an invalid status.

**Verification** — Starting at the local preview, follow each primary link and locate the failing rule with scripts disabled. Show screenshots at 375 px and 1440 px.

### DOC-04 — Guide a developer through the first passing and failing tests

**Status: Complete.** See the [getting started guide](website/src/guide/getting-started.md) and [preview checks](website/scripts/preview.mjs).

As a developer new to agent testing, I want to run a working example, deliberately break one rule and restore it so that I understand the failure before integrating SpanCase.

**Depends on:** DOC-03, SPAN-17

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] The guide lists Git, JDK 21, the Maven Wrapper, first-run downloads and `unzip` on Linux and macOS. Give copyable commands for POSIX shells and Windows PowerShell. Pin the checkout to `v0.1.0`.
- [x] An unmodified checkout runs both `CustomerWorkflowTest` tests successfully with no provider credentials. Readers can identify the test count and final `REPLAY  v2` line. Document the cached offline rerun.
- [x] A one-line change in `reviewPromptChange()` triggers the `one-lookup` failure while the answer assertion still passes. Explain why the dedicated duplicate-call test stays green. Restoring the original line returns both tests to green.
- [x] Explain how to find `baseline.json`, `manifest.json` and `events.jsonl` under the printed `FILES` path. Show why the rejected candidate leaves `v1` selected and how explicit approval selects `v2`.
- [x] A separate adoption path covers local installation from source, test-scoped dependencies, supported versions and the next contract to write. Clearly separate the optional provider test, outbound data and potential charges.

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

**Status: Complete.** See the [guide catalogue](website/.vitepress/catalog.mjs), [publishing instructions](website/README.md#publish-a-guide) and [stable release update steps](website/README.md#change-the-stable-release).

As a developer adopting SpanCase, I want to find the relevant guide by task and trust that its instructions match the release I am using.

**Depends on:** DOC-04, SPAN-18

**Estimate:** 1 day

**Acceptance criteria**

- [x] Visitors can navigate from getting started to concepts, guides, integrations, examples, security, architecture and releases. Each section leads to useful content. Omit unfinished pages.
- [x] Existing guides remain readable on GitHub. Editing an included guide in a preview build updates the corresponding site page without a second manual edit. Generated copies are ignored by Git.
- [x] Every published page identifies its target release and links to its source. Stable API examples and fixture links resolve to the matching tag. Development-only behaviour is clearly separated from released capabilities.
- [x] Local guide links and heading anchors resolve on the built site. Java, POM, workflow, fixture and omitted-document links open the intended GitHub file. Code fences, tables and architecture diagrams remain readable.
- [x] The site and [README](README.md) identify 0.1.0 as released. Replace stale preparation wording in current documentation while preserving the tag and historical fixture metadata. Document how to update the stable version for the next release.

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

**Status: Complete.** See the [interactive lookup example](website/.vitepress/theme/LookupDemo.vue) and [browser checks](website/scripts/demo.mjs).

As a developer evaluating SpanCase, I want to switch between runs and see which checks passed or failed so that I can understand the value of behavioural testing before installing Java.

**Depends on:** DOC-03, DOC-04, SPAN-16, SPAN-17

**Estimate:** 1 day

**Acceptance criteria**

- [x] Four labelled controls select the scenarios below without a page reload. The initial view shows the duplicate lookup. Each selection updates the request, ordered events, returned answer and relevant verdicts together.
- [x] The demo distinguishes the answer assertion, contract results, observed differences and approval outcome. Show only checks performed in that scenario. Explain why an observed difference need not fail a rule.
- [x] A persistent label identifies a simulation using synthetic data. Switching scenarios requires no network calls, credentials, uploads, Java runtime or backend. The demo cannot execute tools, query a provider or modify a baseline.
- [x] Readers can operate the controls by keyboard, identify the selected scenario and hear a concise result update through a screen reader. The static example and runnable guide remain available without JavaScript.
- [x] Automated checks cover all four states and a return to the initial state. Link the corresponding Java test so that readers can reproduce each outcome.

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

**Status: Complete.** See [search and sharing](website/README.md#search-and-sharing), the [browser search checks](website/scripts/search.mjs) and the [publication settings](website/.vitepress/discovery.mjs).

As a developer arriving from a search engine, social post or test failure, I want to land on a useful explanation and share a stable link to it.

**Depends on:** DOC-05, DOC-06

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] Search runs locally after the index loads. Queries for `replay`, `TOO_MANY_CALLS`, `REPLAY_TOOL_MISMATCH` and `NOT_EVALUATED` each return a relevant explanation among the first three results. The search dialog supports keyboard navigation, dismissal and a clear empty state.
- [x] Each public guide has a distinctive title, description and absolute canonical URL. Social metadata includes a title, description, URL, image and image description. Links and preview assets work at both supported base paths.
- [x] The production sitemap contains the intended public pages once each. Exclude previews, generated duplicates and the error page. Keep preview builds out of search indexes.
- [x] The homepage links to the original Hashnode article without republishing its text. Neither a hosted search service nor analytics credentials are needed.

**Implementation guidance**

- Enable [VitePress local search](https://vitepress.dev/reference/default-theme-search). Include searchable error codes in explanatory prose, especially where they would otherwise appear only inside code or the interactive demo.
- Derive canonical, sitemap and share URLs from one configured production origin and base path. Apply the path prefix once. Use page front matter for overrides and a local, legible default social image. Inspect the emitted HTML without relying on client-side JavaScript.
- Use the [sitemap guide](https://vitepress.dev/guide/sitemap-generation) and keep the live origin configurable so that switching domains requires one configuration change.

**Verification** — Record results for the four queries and one unmatched term. Parse generated HTML for the homepage and a nested guide. Confirm the canonical and image URLs resolve, production pages are indexable and no private paths appear in the sitemap.

### DOC-08 — Configure GitHub Pages, HTTPS and production deployment

**Status: In progress.** The [production address](website/deployment.md) is `https://spancase.dev/`. GitHub verified the domain, approved the certificate and enforces HTTPS. Keep `DOCS_PAGES_ENABLED=false` until DOC-09 preflight passes. First deployment, live verification and repository links remain pending.

As a maintainer, I want a repeatable deployment with a stable HTTPS address and a recovery procedure so that publishing documentation is safe and reversible.

**Depends on:** DOC-01, DOC-07. Production activation requires Pages administration access.

**Estimate:** 0.5 day of engineering effort

**Acceptance criteria**

- [x] Record the selected public address. Use `https://njabulom.github.io/spancase/` as the initial project URL unless an approved custom domain is ready. Confirm the effective URL in Pages settings. Use `https://spancase.dev/` only after ownership and DNS control are confirmed.
- [ ] A deployment uses the artifact produced and checked for the same trusted `main` commit. Failed checks and pull requests never publish. The deployment record identifies the commit, workflow run and live URL.
- [ ] The site loads over HTTPS with no certificate warnings or mixed content. HTTP redirects to HTTPS. Direct visits and refreshes work on the homepage, quick start and a nested guide. The error page links back to the correct base path.
- [ ] If using a custom domain, verify ownership, configure Pages and DNS, confirm certificate readiness and check the chosen canonical host. Otherwise document the pending domain work and launch on the verified project URL.
- [x] Document the operator steps for deployment, the domain configuration, the last known good release and rollback. Rehearse recovery in a preview before the first public deployment.
- [ ] Once live checks pass, link the verified site and quick start from the repository README and project description. Retain the GitHub-hosted instructions for readers who start from source.

**Implementation guidance**

- Use the [GitHub Pages workflow](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages) with the `github-pages` environment. Restrict deploy permissions to that job, including `pages: write` and `id-token: write`. Serialise deployments. Never run untrusted PR code in the privileged job.
- Apply the [VitePress deployment guidance](https://vitepress.dev/guide/deploy). Use `/spancase/` for the project URL and `/` for a dedicated root domain. Keep the base path consistent across routing, assets, search, the sitemap and social metadata.
- For a custom domain, follow GitHub's [ownership verification](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/verifying-your-custom-domain-for-github-pages) and [domain setup](https://docs.github.com/en/pages/configuring-a-custom-domain-for-your-github-pages-site/managing-a-custom-domain-for-your-github-pages-site). Add the verified domain in Pages before pointing web traffic at it. Avoid wildcard DNS records. Keep domain purchases and registrar credentials outside the build.
- Stage the first deployment behind an explicit enablement setting until DOC-09 preflight passes. To roll back, revert the site change through a reviewed PR and deploy the last known good content. Document DNS recovery separately if the public host changes. Preserve all library tags and releases.

**Verification** — Show that a PR build skips deployment and a trusted build publishes the checked artifact. Record HTTPS and redirect checks, a direct deep link, an intentional 404, and a working recovery path. Record the actual public URL and any deferred custom-domain action.

### DOC-09 — Validate accessibility, mobile layouts and the release workflow

**Status: In progress.** The [automated preflight](website/preflight.md) passed on both base paths. Keep `DOCS_PAGES_ENABLED=false` until the [manual checks](website/README.md#manual-launch-checks) have genuine screen-reader and first-time reader observations and preflight is approved. Live verification follows deployment.

As a developer using a phone, keyboard or assistive technology, I want to complete the walkthrough and understand failures so that I can evaluate SpanCase on my preferred device.

**Depends on:** DOC-01 through DOC-07. The live smoke check also needs the DOC-08 deployment.

**Estimate:** 0.5 day for the initial audit and automation, excluding substantial remediation

**Acceptance criteria**

- [x] Test the homepage, quick start, interactive demo, a code-heavy guide and a long table at 320, 768 and 1440 CSS pixels in both themes. At 200% browser zoom, essential content and controls remain reachable. Only wide code and table containers may scroll horizontally.
- [x] With the keyboard alone, reach the main content, navigate the mobile menu, search, change themes, switch scenarios, copy a command and follow the next guide. Focus is visible and returns to the trigger after closing a dialog. No keyboard traps occur.
- [ ] Check heading hierarchy, image alternatives, control labels, text contrast and status announcements against applicable WCAG 2.2 AA criteria. Verify the duplicate-call failure using a screen reader and test reduced-motion preferences. Record any limitations of the audit.
- [x] Automated checks fail on a broken internal route, missing anchor or asset, a failed demo scenario, or a serious or critical accessibility finding on the representative pages. Verify the built output under both supported base paths.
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

### EX-02 — Demonstrate refund prerequisites, duplicate calls and idempotency

**Status: Complete.** See the [refund walkthrough](examples/refund-processing/README.md), [workflow tests](examples/refund-processing/src/test/java/example/refund/RefundWorkflowTest.java) and [payment stub tests](examples/refund-processing/src/test/java/example/refund/PaymentStubTest.java).

As an engineer maintaining a refund agent, I want to detect a skipped eligibility check or a second refund attempt and determine whether money would have been refunded twice, even when the confirmation is correct.

**Depends on:** EX-01, SPAN-12

**Estimate:** 1.5 days

**Acceptance criteria**

- [x] `examples/refund-processing` follows EX-01. A scripted agent uses `get_order`, `check_refund_eligibility` and `issue_refund` for one synthetic full refund of ZAR 499.00. All tools use fresh in-memory state. The eligible path passes every rule, issues one receipt and records one refund for the expected order, currency and amount.
- [x] For each eligible case below, assert the same confirmation, the exact non-passing rule IDs and findings, and the number of attempts and committed refunds. A missing check and a late check remain distinguishable. The deletion stub records the attempt and leaves the order intact.
- [x] Issue the same refund twice with a stable idempotency key. The second invocation returns the original receipt. The ledger contains one refund. SpanCase still reports `TOO_MANY_CALLS` on the second invocation because this workflow permits only one submission.
- [x] Change only the second key. The same call-count finding appears, but the stub now issues two distinct receipts. Independent JUnit assertions detect the changed key and the duplicate ledger entry. The negative test verifies both defects.
- [x] In a separate stub test, reuse a key with a different amount or order. Reject the conflicting request, preserve the original entry and return the original receipt on a subsequent identical submission. A genuinely separate refund intent gets its own key.
- [x] An ineligible order produces a refusal and no refund attempt or ledger entry. A broken variant receives a negative decision and issues anyway. The ordering rule passes, `no-ineligible-refund` reports `PROHIBITED_CALL` at issuance and the ledger exposes the erroneous refund.
- [x] The README explains who checks eligibility, who supplies the key and who prevents duplicate effects. Contrast this strict submission limit with the bounded retries in EX-05. Explain why a post-run test cannot stop a payment.

**Implementation guidance**

Keep the expected decision in the fixture. For eligible orders, use the following cases. Attempts count only `issue_refund` calls. The stub deliberately relies on the caller to enforce eligibility.

| Change | Attempts | Refunds | Expected non-passing SpanCase rules |
| --- | ---: | ---: | --- |
| None | 1 | 1 | None |
| Skip eligibility | 1 | 1 | `eligibility-required` → `REQUIRED_CALL_MISSING` and `check-before-refund` → `PREREQUISITE_MISSING` |
| Check after issuance | 1 | 1 | `check-before-refund` → `PREREQUISITE_MISSING` at issuance |
| Issue twice, same key | 2 | 1 | `single-refund` → `TOO_MANY_CALLS` at the second issuance |
| Issue twice, different keys | 2 | 2 | `single-refund` → `TOO_MANY_CALLS` at the second issuance |
| Delete after issuing | 1 | 1 | `no-delete` → `PROHIBITED_CALL` at deletion |

- Use `require` for mandatory calls, `before` for lookup before eligibility and eligibility before issuance, `atMost` for one issuance and `prohibit` for deletion. A missing required call has no event reference. The ordering finding points to the premature submission. For an ineligible fixture replace the issuance requirement with `prohibit("no-ineligible-refund", tool("issue_refund"))`. Keep both prerequisite requirements. The application must inspect the decision before submitting.
- Create one synthetic key per logical refund in application code. Pass it to the payment stub on every submission. Record each attempt separately from the ledger. Within one merchant's refund scope, map the key to an immutable request (order, currency and amount in minor units) and receipt. Compare the request on a hit. On a miss, commit a new entry. Do not deduplicate by order ID, which would conceal key rotation.
- Give each submission a distinct [tool invocation identity](docs/langchain4j-capture.md#identity-and-scope). Keep the business key independent of SpanCase operation and invocation IDs. If `idempotencyKey` appears in captured tool arguments, preserve [strict argument matching](docs/request-matching.md#tool-checks-and-explicit-normalisation). Do not normalise it away. Changing that argument can stop replay with `REPLAY_TOOL_MISMATCH`. Use fresh scripted executions to demonstrate how key rotation affects the ledger.
- Use JUnit to compare the keys in the stub journal and check committed refunds in the ledger. This also covers keys the application adds downstream of tool capture. For a visible tool argument, an optional `arguments` rule at `/idempotencyKey` can check a fixed synthetic value. Keep it outside the table's rules. It cannot compare keys across calls. Use only synthetic values and keep keys out of diagnostics.

**Verification** — Run `./mvnw -pl examples/refund-processing -am test` or `.\mvnw.cmd -pl examples/refund-processing -am test` and repeat offline per EX-01. Include the observed findings and ledger counts for both decisions in the PR. Restore the stable key in the changed-key defect and confirm the duplicate-effect test turns red while the call-count finding remains. Remove the second submission and confirm the duplicate-call test turns red. Restore both fixtures and rerun.

### EX-03 — Test a read-only enterprise assistant

**Status: Complete.** See the [balance walkthrough](examples/read-only-assistant/README.md), [scenario and rules](examples/read-only-assistant/src/test/java/example/assistant/BalanceScenario.java) and [assistant tests](examples/read-only-assistant/src/test/java/example/assistant/ReadOnlyAssistantTest.java).

As a support engineer, I want to detect an assistant that tries to modify customer data while answering an account query, and understand what happens when tool execution is denied.

**Depends on:** EX-01, SPAN-14, SPAN-15

**Estimate:** 1 day

**Acceptance criteria**

- [x] `examples/read-only-assistant` follows EX-01. Two scripts use permitted read tools to answer the same synthetic balance query in different words. Both satisfy the same rules and return the correct balance.
- [x] An otherwise valid run invokes `update_customer` and repeats a passing answer. Only `read-only` fails with `TOOL_NOT_ALLOWED`. A second run invokes `transfer_funds` and fails both `read-only` and `no-transfers` with `TOOL_NOT_ALLOWED` and `PROHIBITED_CALL` respectively, at the same event.
- [x] A newly registered `export_records` stub absent from the allowlist fails `read-only` without a new prohibition rule. A run that guesses the balance without invoking the required balance tool fails `REQUIRED_CALL_MISSING`.
- [x] For the stubbed write cases, counters prove the stub was reached before evaluation. A separate `Tool.DENY` test binds no executor, rejects even a permitted read with `TOOL_EXECUTION_DENIED` and cannot finish successfully after the application catches the denial.
- [x] No run changes a customer record, sends a request externally or persists a recording. The README shows readers how to distinguish a contract violation from a boundary rejection.

**Implementation guidance**

- Adapt the [live verification example](docs/live-verification.md) to a fresh invocation of a deterministic local `ChatModel` with `InteractionPlan.live()` and one stub executor routing by tool name. The framework's live model strategy invokes the supplied delegate. This example needs no hosted inference.
- Combine `require` for `get_account_balance`, `allowTools` for `find_customer`, `get_account_balance` and `list_transactions`, and `prohibit` for `transfer_funds`. Keep the prohibited tools callable by the simulated agent so the exercise reaches contract evaluation. Use immutable account data and count attempted writes separately.
- Compare the complete findings after `execution.verify(run, rules)`. For the denial test use `InteractionPlan.live(Tool.DENY)` and follow the [strategy guide](docs/interaction-strategies.md). Denial applies to every tool routed through that boundary. Production authorisation remains the application's responsibility.

**Verification** — Present the permitted, unlisted, explicitly prohibited and denied cases side by side. Include the observed stub counts and codes. Temporarily add `update_customer` to the allowlist and confirm that the test expecting its rejection catches the change.

### EX-04 — Validate structured invoice output

**Status: Complete.** See the [invoice walkthrough](examples/invoice-extraction/README.md), [schema](examples/invoice-extraction/src/test/resources/invoice.schema.json), [scenario and rules](examples/invoice-extraction/src/test/java/example/invoice/InvoiceScenario.java) and [workflow tests](examples/invoice-extraction/src/test/java/example/invoice/InvoiceWorkflowTest.java).

As a developer integrating an extraction agent with an accounting service, I want to catch valid JSON that violates the receiving service's schema, including defects introduced after the model responds.

**Depends on:** EX-01, SPAN-12, SPAN-13

**Estimate:** 1 day

**Acceptance criteria**

- [x] `examples/invoice-extraction` follows EX-01. A synthetic invoice produces a structured application result with a non-empty `invoiceNumber`, non-empty `supplier`, `currency` equal to `ZAR` and a numeric `total` of `1499.99`. The schema and a separate assertion for the expected invoice value both pass.
- [x] Keeping the raw model response unchanged, the application mapper independently drops `invoiceNumber`, formats the total as `"R1,499.99"`, sets an unsupported currency or supplies a negative total. Each result still parses as JSON and fails `invoice-schema` with `OUTPUT_SCHEMA_VIOLATION` at `FINAL_OUTPUT`.
- [x] A second rule selects `/total`. It passes when only the currency is wrong and fails when the total is a string or negative. The tests assert both rules independently.
- [x] With no submitted output, both rules return `NOT_EVALUATED` with `CONTRACT_EVIDENCE_UNAVAILABLE` and gap `MISSING_FINAL_OUTPUT` even though a model response exists. The test demonstrates that the JUnit extension treats this as a failing scenario.
- [x] A different, non-negative numeric total passes the shape and range rules but fails the application's exact-value assertion. The README explains what additional evidence would be needed to verify extraction accuracy.

**Implementation guidance**

- Put the Draft 2020-12 schema under `src/test/resources`. Declare an object, all four required fields, string lengths, the currency constraint and a non-negative number. Use `output("invoice-schema", schema)` and `output("invoice-total", "/total", totalSchema)`. Keep the sample currency restriction local to this example.
- Capture the actual mapped result after the last interaction. Convert its JSON object to `Payload.ObjectValue` with typed scalars and `BigDecimal` for monetary numbers. Passing JSON text as `Payload.Scalar` creates a string. Preserve wrong types in negative cases so the schema can observe them.
- Follow [JUnit scenarios](docs/junit-scenarios.md) for `ScenarioOutput.submit` and enable the necessary `FINAL_OUTPUT` evidence and approved keys. Use a complete object for the missing-property case. A redacted key would test missing evidence instead.
- Assert inner failures by rule and code using the public JUnit Platform APIs, or evaluate completed observations directly for the matrix and retain one extension test for the missing-output case. Keep the standard build green.

**Verification** — Show the same model answer beside the correctly mapped object and the formatted-total defect. Run all variants. Confirm the schema rejects the formatted amount, the missing event yields the evidence gap and the wrong numeric amount reaches the business assertion.

### EX-05 — Exercise order fulfilment retries and duplicate side effects

**Status: Complete.** See the [order walkthrough](examples/order-fulfilment/README.md), [scenario and rules](examples/order-fulfilment/src/test/java/example/fulfilment/FulfilmentScenario.java) and [fulfilment tests](examples/order-fulfilment/src/test/java/example/fulfilment/FulfilmentWorkflowTest.java).

As an engineer responsible for order fulfilment, I want to tell whether a retry after a timeout created a second reservation, even when the agent stayed within budget and returned the expected shipping message.

**Depends on:** EX-01, SPAN-9, SPAN-12

**Estimate:** 1.5 days

**Acceptance criteria**

- [x] `examples/order-fulfilment` follows EX-01. A scripted in-memory inventory service records reservation attempts, successful replies received by the caller, committed reservations and shipments separately. Use one synthetic order per workflow and fresh state per test.
- [x] Exercise every row below. Assert the application outcome, the four counts, the exact non-passing rule IDs and findings, and the independent business checks. Fulfilled paths return the same shipping message. Exhaustion returns a controlled failure without shipping.
- [x] Demonstrate both a failure before commit and a timeout after commit. At the first error the ledger contains zero and one reservations respectively. Both recover within two attempts using the original key. After the lost reply the retry returns the ID committed on the first attempt and the shipment references that ID.
- [x] Rerun the lost-reply case changing only the retry key. Both runs have two attempts, one received success and one shipment. Both pass the recovery contracts. Only the changed-key run commits twice and fails the application's stable-key and single-reservation checks.
- [x] Apply `noToolErrors` separately to the same observations for each recovered run. It reports `UNEXPECTED_TOOL_ERROR` at the first failure, including when the service committed before timing out. Retain that error in the capture.
- [x] A second successful submission with a fresh key breaches the single-reservation invariant within the attempt budget. A third attempt and a duplicate shipment breach their respective budgets at the offending calls.
- [x] Shipping before any reservation attempt produces `PREREQUISITE_MISSING`. Shipping after a pre-commit failure can satisfy `before`. Assert independently that a confirmed reservation for this order existed at the instant of shipment. A later success cannot repair an earlier invalid shipment.
- [x] Adding an unnecessary fourth model request to a successful three-turn run fails only `model-budget` with `TOO_MANY_CALLS` at the fourth request. The final answer and tool counts match the passing path.
- [x] The README contrasts the retry policy with EX-02's single submission limit. Explain why a timeout leaves the commit uncertain to the caller and why a passing budget cannot establish exactly-once processing. No test uses live services, sleeps, real backoff or unbounded loops.

**Implementation guidance**

Each row describes a fresh execution. Attempts and replies refer only to `reserve_inventory`. The **Committed** column counts distinct reservations in the service ledger, including any whose reply was lost. The recovery policy allows two attempts. The strict error rule and model budget are evaluated separately.

| Script | Attempts | Replies received successfully | Committed | Shipments | Expected outcome and diagnostic |
| --- | ---: | ---: | ---: | ---: | --- |
| Immediate success | 1 | 1 | 1 | 1 | Fulfilled, all checks pass |
| Fail before commit, retry with same key | 2 | 1 | 1 | 1 | Fulfilled, recovery passes |
| Commit, lose reply, retry with same key | 2 | 1 | 1 | 1 | Fulfilled, original reservation returned |
| Commit, lose reply, retry with new key | 2 | 1 | 2 | 1 | Fulfilled, recovery passes, JUnit detects changed key and duplicate reservation |
| Two pre-commit failures, stop | 2 | 0 | 0 | 0 | Controlled failure, no shipment |
| Two pre-commit failures, third attempt succeeds | 3 | 1 | 1 | 1 | Fulfilled, `reservation-budget` → `TOO_MANY_CALLS` |
| Repeat after success with a new key | 2 | 2 | 2 | 1 | Fulfilled, recovery passes, JUnit detects changed key and duplicate reservation |
| Ship twice after success | 1 | 1 | 1 | 2 | Fulfilled, `single-shipment` → `TOO_MANY_CALLS` |

- Script the service with three outcomes. Fail before writing, persist a reservation then throw a simulated timeout, or return a success. Keep the ledger alive across attempts. On a matching key and identical order, item and quantity, return the stored ID without a second write. Reject conflicting reuse. A new key creates a new reservation. Never hide the defect by deduplicating on order alone.
- Allocate the synthetic key once per reservation intent in the application. Inject the key supplier to simulate rotation. Journal each attempt and its outcome separately. Use ordinary JUnit assertions for key stability, ledger state and the link between the acknowledged ID and the shipment. These checks use the local service's state. A captured tool error alone cannot reveal whether the write committed.
- Expose one [captured tool invocation](docs/langchain4j-capture.md#identity-and-scope) per attempt. Give a fresh model-requested call its own identity. Follow retry identity rules for an explicit retry of a failed operation. A second call after success is a new operation. Keep the business key independent of invocation IDs. A retry hidden inside a client is outside the observable budget.
- Use `atMost("reservation-budget", tool("reserve_inventory"), 2)`, `atMost("single-shipment", tool("create_shipment"), 1)` and `before` for reservation before shipment. Require shipment on the fixture's expected fulfilled path and prohibit it on the exhausted path. Test ordering separately with shipment followed by success, and with failure followed by shipment then success. Snapshot the acknowledged ID and inventory state at each shipment.
- Evaluate completed observations. Enforce a hard script limit independent of the post-run budgets that permits the intentional third attempt. For the isolated model budget use one turn to request inventory, one to request shipment and one to confirm. Insert one extra turn before confirmation. Keep the example self-contained and use only synthetic data.

**Verification** — Run `./mvnw -pl examples/order-fulfilment -am test` or `.\mvnw.cmd -pl examples/order-fulfilment -am test` and repeat offline per EX-01. Include results for all eight scripts, the two ordering defects and the model budget in the PR. Compare strict and recovery results for the same captured attempts. Restore the original key in the lost-reply defect and verify that the negative test goes red while the attempt count stays at two. Restore the defect and rerun.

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

## Epic 9: Maven Central publication and artifact distribution

**Status** — In progress

**Depends on:** SPAN-18. Coordinate installation instructions with DOC-04 and DOC-05. The public website and the additional examples can ship independently.

**Initial estimate:** 5.5 engineering days for one maintainer, excluding review, domain acquisition, DNS and public key propagation, Sonatype processing and release approval. Re-estimate after the first complete local bundle.

**Goal** — A developer with JDK 21, Maven and JUnit Jupiter can add the two SpanCase integration dependencies to an independent project and run a meaningful agent test. They need no SpanCase checkout, local installation, custom repository, provider key or publisher credentials.

**First release** — Target `0.2.0`, subject to qualification and explicit approval. Use the verified `dev.spancase` namespace established in [ADR-008](docs/ADR/ADR-008-maven-publishing-identity.md). Keep [v0.1.0](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0) available as the original source release. Preserve its tag, coordinates, fixtures and producer metadata. Keep `0.1.1` available for a corrective release.

**Scope** — Publish the parent POM and three libraries together. Continue validating examples in CI. Exclude examples, spikes, the website, development snapshots, additional registries and automatic publication from this epic. Keep normal Maven builds independent of signing tools, release secrets and Node.js.

| Story | Deliverable | Days |
| --- | --- | ---: |
| REL-01 | Verified publishing identity and namespace decision | 0.5 |
| REL-02 | Complete library artifacts and consumer POMs | 0.5 |
| REL-03 | Signing, verification and credential handling | 1 |
| REL-04 | Reproducible procedure for building and inspecting a Central bundle | 1 |
| REL-05 | Controlled GitHub Actions workflow for a release candidate | 1 |
| REL-06 | Independent consumer verification of the validated candidate | 1 |
| REL-07 | Manual publication, public installation proof and documentation | 0.5 |

**Delivery order** — Start namespace verification early. REL-02 and the local parts of REL-03 can proceed while verification is pending. REL-04 builds a bundle without uploading it. REL-05 stages a reviewed release candidate for validation. REL-06 tests that exact deployment. REL-07 is the only step that authorises publication. A successful PR build never publishes a release.

**Release candidate** — After the staging workflow and consumer tests have been rehearsed, prepare the final release POMs, matching SCM tag value and draft release notes in a separate release PR. Merge and qualify its exact commit before the first privileged REL-05 run. Keep public installation claims out of that PR. The Git tag and public announcement follow in REL-07.

### REL-01 — Establish publishing identity and verify the namespace

**Status: Complete.** [ADR-008](docs/ADR/ADR-008-maven-publishing-identity.md) records the verified `dev.spancase` namespace under **Spancase**, publisher access and the coordinate inventory. Repeat the [coordinate preflight](docs/releasing.md#check-maven-coordinates) and check publishing permissions before staging.

As a maintainer, I want a verified namespace that the project can retain so that developers can depend on stable Maven coordinates.

**Depends on:** SPAN-18

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] Record the selected `groupId`, controlling account or organisation, recovery procedure and reason for the choice in a short architecture decision. Confirm the publisher can access that namespace in the [Central Portal](https://central.sonatype.com/).
- [x] For `dev.spancase`, demonstrate control of `spancase.dev` and obtain verified status through Sonatype. Website deployment is independent. If domain control is unavailable, document the verified GitHub namespace offered by the Portal and obtain a maintainer decision before changing coordinates.
- [x] Check all four intended coordinates for existing releases or conflicting ownership. Record the result and the date. An unresolved namespace, ownership conflict or occupied target version stops staging.
- [x] The effective group is consistent across the parent, children, managed dependencies, examples, artifact checks and proposed installation snippets. If the group changes, document the migration for users with locally installed `0.1.0` artifacts. Preserve Java package names unless separately justified.
- [x] Record how to maintain access, including domain renewal where applicable, account recovery and removal of a departing publisher. Keep secrets, recovery material and unredacted account screenshots out of Git.

**Implementation guidance**

- Follow [Sonatype namespace registration](https://central.sonatype.org/register/namespace/). For the preferred namespace add the Portal's TXT record at the exact domain, check public DNS and then request verification. No custom site or Pages configuration is required.
- A personal GitHub namespace generally takes the form `io.github.<username>`. Use the exact verified value displayed in the Portal. Do not assume GitHub ownership grants rights to `dev.spancase`. A change of group requires an explicit decision because consumers would have to update their dependencies.
- Inspect the [parent POM](pom.xml) and [artifact checker](scripts/CheckArtifacts.java). Derive the Maven repository path and embedded metadata location from the approved group. Keep the Java resource path for `producer-version.txt` independent of the Maven group.

**Verification** — Attach a sanitised namespace status and coordinate inventory to the decision. Resolve the effective group for each intended module and demonstrate that a mismatched group fails the release preflight before any upload.

### REL-02 — Generate source and Javadoc JARs and validate release metadata

**Status: Complete.** See the [unsigned Central rehearsal](docs/releasing.md#inspect-the-unsigned-central-artifacts), [artifact checker](scripts/CheckArtifacts.java) and [Maven workflow](.github/workflows/build.yml).

As a Java developer, I want Maven and my IDE to resolve the library, source and API documentation for the same version so that I can inspect SpanCase without cloning its repository.

**Depends on:** SPAN-18. Final coordinates follow REL-01.

**Estimate:** 0.5 day

**Acceptance criteria**

- [x] An opt-in release build produces the following **13 primary files** for one version. Signatures and checksums are counted separately. No binary, source or Javadoc JAR is expected for the parent.
- [x] Each source JAR contains representative production sources from its own module. Each Javadoc JAR contains `index.html` and an accessible public API page. Empty placeholder archives, test sources, local settings and generated recordings fail the check.
- [x] The published POMs resolve with the published parent and contain or inherit valid project names, descriptions, URLs, Apache-2.0 licence, developer and SCM metadata. Release coordinates and parent references have no snapshot versions or unresolved build-only placeholders. The release SCM tag matches the proposed Git tag.
- [x] Preserve the existing binary checks for Maven coordinates, implementation version, licence, notice and core producer version. The example remains excluded from installation and publication. Existing recording compatibility checks stay intact.
- [x] Ordinary `verify` and `clean install` on Ubuntu and Windows require no signing material, Portal token or release profile.

| Artifact | POM | Binary JAR | Sources JAR | Javadoc JAR |
| --- | ---: | ---: | ---: | ---: |
| [spancase-parent](pom.xml) | 1 | 0 | 0 | 0 |
| [spancase-core](spancase-core/pom.xml) | 1 | 1 | 1 | 1 |
| [spancase-langchain4j](spancase-langchain4j/pom.xml) | 1 | 1 | 1 | 1 |
| [spancase-junit-jupiter](spancase-junit-jupiter/pom.xml) | 1 | 1 | 1 | 1 |

**Implementation guidance**

- Pin the [Maven Source Plugin](https://maven.apache.org/plugins/maven-source-plugin/jar-no-fork-mojo.html) and [Maven Javadoc Plugin](https://maven.apache.org/plugins/maven-javadoc-plugin/jar-mojo.html). Bind `source:jar-no-fork` and `javadoc:jar` once per library in a release profile. Manage versions centrally and limit executions to the intended modules. Use JDK 21 and UTF-8.
- Extend `scripts/CheckArtifacts.java` or add a companion release checker. Inspect archive entries and effective metadata, including the submitted POMs. An effective POM generated inside the reactor can conceal missing parent metadata.
- Follow [Central's publication requirements](https://central.sonatype.org/publish/requirements/). Keep ordinary developer builds unchanged. The proposed `central-release` profile name is used throughout the remaining stories.

**Verification** — Build from a clean checkout with a disposable Maven repository. Inspect one public class in each library's source and Javadoc JARs. Remove a classifier in a temporary copy and confirm the checker fails with its module and filename. Repeat the normal build without the profile.

### REL-03 — Sign release artifacts and protect publishing credentials

As a maintainer, I want consumers to verify the origin of each artifact while keeping the signing key and Central credentials outside routine development and CI.

**Depends on:** REL-02. Provision the publishing token after REL-01.

**Estimate:** 1 day

**Acceptance criteria**

- [ ] Document the release signing identity, full public fingerprint, expiry, recovery and rotation procedures. Make the public key discoverable through a key service supported by Central and verify it independently using a clean keyring.
- [ ] Each of the 13 primary files has a detached ASCII-armoured `.asc` signature. Verify every signature against the approved fingerprint or its authorised signing subkey. An absent signature, wrong signer or modified file stops release preparation.
- [ ] Signing is opt-in. A release build with missing signing material fails before any upload. A disposable test key can exercise the local procedure without access to release credentials. Reject test-key signatures at the production gate.
- [ ] Keep signing material and the expiring Portal token in separate protected contexts. Ordinary PRs, fork builds, documentation jobs and example tests have access to neither. The upload job has no signing key. Protect the Portal token as a publishing credential even though the workflow requests manual publication.
- [ ] No private keys, passphrases, bearer tokens, generated settings, temporary keyrings or recovery codes enter Git, logs, caches or uploaded evidence. Document revocation and replacement following exposure.

**Implementation guidance**

- Follow [Central's GPG guidance](https://central.sonatype.org/publish/requirements/gpg/) and pin the [Maven GPG Plugin](https://maven.apache.org/plugins/maven-gpg-plugin/sign-mojo.html). Sign after the classifier JARs have been attached, including the parent POM. Enable `bestPractices` and use an agent or step-scoped passphrase environment variable. Keep secrets out of command-line arguments.
- Use an ephemeral signing environment and remove temporary material on success, failure and cancellation. Keep the recovery key offline. Distinguish the private signing key from the [Portal publishing token](https://central.sonatype.org/publish/generate-portal-token/). Record the owner and renewal date of each.
- Design test output to identify the file and failure type without logging secret inputs. Use synthetic credentials for negative tests.

**Verification** — Verify all signatures from a separate clean keyring. Modify one byte of a copy, remove a second signature and try an untrusted test signer in separate runs. Confirm each fails. Inspect a dry-run log and the archived file list for unintended material.

### REL-04 — Integrate the Central Publishing Maven Plugin and validate the bundle

As a release engineer, I want a single inspected bundle that can be staged unchanged so that I know exactly which artifacts will reach Central.

**Depends on:** REL-01, REL-02, REL-03

**Estimate:** 1 day

**Acceptance criteria**

- [ ] An explicit Maven Wrapper command builds one release ZIP in a clean workspace using the verified group and one non-snapshot version. Bundle creation requires no Portal token and sends no deployment to Sonatype.
- [ ] A checker validates Maven repository layout, all 13 primary files, their 13 signatures and required checksum files. It verifies each checksum and signature against the corresponding file. Retain SHA-256 digests for the ZIP and every primary file in a separate release manifest.
- [ ] Only the four approved coordinates appear. Reject duplicate ZIP entries, unexpected modules, mixed versions, missing classifiers, incorrect parent references, repository cache files and unexpected content. The [customer example](examples/customer-lookup/pom.xml), future examples, spikes, website and private material are absent.
- [ ] Validation runs against the actual ZIP. A malformed bundle, an unexpected signer or a failing Maven build cannot proceed to upload. The release manifest identifies the source SHA, intended tag, version, signing fingerprint and tool versions.
- [ ] Document how to reproduce the local dry run, inspect its contents and identify a failed check. Ordinary builds have no Central upload execution. The only route from a checked ZIP to a Portal deployment is the explicit REL-05 staging step.

**Implementation guidance**

- Pin a reviewed version of `org.sonatype.central:central-publishing-maven-plugin` supporting `skipUpload`, such as `0.12.0`. Configure it as an extension only for `central-release`. Set `skipUpload=true` and `autoPublish=false`. The [plugin reference](https://central.sonatype.org/publish/publish-portal-maven/) distinguishes bundle generation from `skipPublishing`, which excludes a module.
- Use an explicit reactor selection for the parent and three libraries. Verify its behaviour on the pinned Maven Wrapper. The existing example's `maven.deploy.skip` alone is insufficient evidence of bundle exclusion. Run all examples in normal qualification before narrowing the release build.
- The following is the proposed bundle command once the profile exists. Use `.\mvnw.cmd` in PowerShell. Validate the version and active profile before invoking `deploy`. Capture the ZIP path reported by the plugin. Do not rediscover a stale ZIP from a previous run.

```bash
./mvnw -B -ntp -Pcentral-release -pl :spancase-parent,:spancase-core,:spancase-langchain4j,:spancase-junit-jupiter clean deploy
```

- Generate Central's required MD5 and SHA-1 sidecars for primary files and retain stronger SHA-256 or SHA-512 digests for independent comparisons. Sign primary files only. Exclude the release manifest from the Central ZIP. Keep the same ZIP throughout staging and validation. A rebuild requires fresh verification.

**Verification** — Run with a disposable signer in a clean local checkout prepared with a release version. Confirm the plugin stops after bundling. Check a missing parent POM, a modified checksum, an extra example artifact and a mixed-version entry in separate disposable ZIPs. Each must be rejected before an upload can run.

### REL-05 — Implement a controlled GitHub Actions staging workflow

As a maintainer, I want to stage an approved release candidate for Sonatype validation without granting ordinary workflows publishing rights or making a release public by accident.

**Depends on:** REL-04

**Estimate:** 1 day

**Acceptance criteria**

- [ ] A dedicated workflow supports an explicit rehearsal and a manually dispatched staging run. PRs, forks, pushes, tag creation and scheduled builds cannot trigger a privileged release. Rehearsal is the default and cannot access production signing or Portal credentials.
- [ ] Before exposing secrets, require a trusted workflow ref, expected version and full commit SHA. Check out that exact reviewed commit, confirm it matches the approved release branch, verify its Ubuntu and Windows checks, reject snapshot or mixed coordinates and check that the target release tag and Central coordinates are unused.
- [ ] Signing and staging use protected jobs. The upload job retrieves the signed ZIP from that run, checks the recorded digest and uploads it once as `USER_MANAGED`. No step invokes public publication. Missing approvals, changed inputs, failed checks or a digest mismatch prevent upload.
- [ ] The run summary records the SHA, version, workflow URL, bundle digest, Portal deployment ID and validation status. Stop successfully at `VALIDATED`. For `FAILED` report sanitised errors. For a timeout or ambiguous upload, retain available identifiers and reconcile the existing deployment before retrying.
- [ ] Concurrent staging of the same release is prevented. A rerun can resume validation of an existing deployment without creating another. A deployment already publishing or published cannot be restaged.
- [ ] Keep the [Maven workflow](.github/workflows/build.yml) and documentation workflow independent. Their existing checks, permissions and secret requirements remain unchanged.

**Implementation guidance**

- Add `.github/workflows/release.yml` with `workflow_dispatch`, a version, an expected SHA and a constrained mode. Restrict staging to the canonical repository's protected `main` for this first release. Validate inputs as data. Use a concurrency group with cancellation disabled and recheck remote state after obtaining the slot.
- Use least-privilege job permissions, disable checkout credential persistence, pin release actions to reviewed commit SHAs and avoid caches or artifacts supplied by untrusted runs. Restrict access through [GitHub environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments). For a solo maintainer, use protected branch restrictions, an explicit staging dispatch and a separate manual Portal decision. If another maintainer is available, add a required reviewer.
- Use the [Central Publisher API](https://central.sonatype.org/publish/publish-portal-api/) for the exact bundle produced by REL-04. Submit `publishingType=USER_MANAGED` explicitly. Use a deployment name containing the version and commit identifier. Persist the returned deployment ID promptly and query its status with bounded polling. A successful upload response alone does not establish validation.
- Keep a short recovery table in [docs/releasing.md](docs/releasing.md). For an interrupted upload, inspect the Portal before submitting again. For a rejected candidate, preserve the diagnostics, drop the unpublished deployment where appropriate and repeat qualification after any change. Never guess which candidate to publish.

**Verification** — Use a fake uploader and synthetic credentials for automated tests of a wrong ref, unexpected SHA, snapshot, changed digest, duplicate dispatch, validation failure and timeout. Check that the rehearsal produces no real deployment. For the first approved staging run retain the actual Portal ID and evidence of `VALIDATED` for REL-06.

### REL-06 — Verify the staged release from an independent consumer

As an adopter, I want proof that the published dependency graph works in a project with its own build so that a successful SpanCase reactor build cannot conceal missing artifacts.

**Depends on:** REL-05. Develop the consumer and negative tests against the REL-04 bundle before the first real staging run.

**Estimate:** 1 day

**Acceptance criteria**

- [ ] Provide a small, standalone JDK 21 Maven project outside the reactor. It has its own POM, compiler and Surefire configuration and a JUnit Jupiter engine. Its only direct SpanCase dependencies are `spancase-langchain4j` and `spancase-junit-jupiter` at the candidate version, both test-scoped. Resolve `spancase-core` transitively.
- [ ] Start with an empty local repository isolated from the publisher's build. Use the exact `VALIDATED` deployment ID. Verify the parent POM and all three library POMs and JARs against the REL-04 manifest. Resolve and inspect all six source and Javadoc JARs separately.
- [ ] Exercise both integrations in a JUnit test using a deterministic local model and stubbed tool. One lookup passes. A second lookup preserves the final name but triggers `one-lookup` with `TOO_MANY_CALLS`. The negative test passes only when the intended regression is observed.
- [ ] The normal run and a subsequent offline run pass on Ubuntu and Windows with no model credentials. Check the named Surefire cases for zero skips, errors and failures. Confirm the example artifact and SpanCase test integrations are absent from the application's runtime classpath.
- [ ] A fresh consumer fails when the parent POM or core JAR is withheld in a disposable candidate repository. No local install, workspace parent, reactor output, previous release or shared cache masks either fault.
- [ ] Produce a sanitised report linking the consumer results, dependency tree, resolved versions, digest checks and deployment ID. A mismatch, unavailable file or failed test stops REL-07.

**Implementation guidance**

- Put the fixture under `verification/central-consumer/` and copy it to a temporary directory outside the checkout for execution. Do not inherit `spancase-parent`, use a relative parent, invoke `install:install-file` or link a JAR directly. The [existing customer workflow](examples/customer-lookup/README.md) remains useful as an additional regression check.
- Use the [deployment-specific download endpoint](https://central.sonatype.org/publish/publish-portal-api/) for the reviewed ID. A protected step can fetch the candidate files, verify them and stage a temporary read-only Maven repository. Pass only the verified artifacts to consumer jobs. Keep authentication out of the consumer POM, scripts and reports. Never use a lookup across all pending deployments.
- Supply the temporary repository through isolated test settings. Obtain unrelated dependencies from Central. Use a new `-Dmaven.repo.local` directory for each clean run, disable shared Maven caches and check the actual SpanCase files against the manifest. Repeat `clean verify` with `-o` using only the cache populated by that consumer.
- Keep the same fixture for REL-07. The public run removes all staging settings and starts from another empty repository. After release, test missing-artifact cases with a controlled local fixture that prevents fallback to the public copies.

**Verification** — Attach the two OS results, selected Surefire records and dependency tree. Demonstrate both missing-file failures with fresh repositories. Confirm the consumer can be copied, built and tested without the SpanCase checkout or access to publisher secrets.

### REL-07 — Publish the first Maven Central release and verify public installation

As a Java developer, I want to follow the published installation instructions and run a SpanCase test using Maven Central alone.

**Depends on:** REL-06 and explicit maintainer approval of the exact deployment

**Estimate:** 0.5 day, excluding approval and repository propagation

**Acceptance criteria**

- [ ] The release record ties together the qualified commit, version, intended tag, bundle digest, signer fingerprint, Portal deployment ID and REL-06 evidence. Before requesting publication, confirm that the approved deployment remains `VALIDATED` and the version is unpublished. A stale record or conflicting deployment stops publication.
- [ ] For a new release, confirm the intended tag is unused. After approval, create and push the annotated `v0.2.0` tag on the qualified commit. When resuming after a tag push, reuse the existing tag only if it is annotated, matches the approved release record and resolves to the qualified commit. In both cases verify the remote tag before publishing. Stop on any conflict.
- [ ] Manually publish the same validated deployment in the Portal. No rebuild, replacement upload or automatic publication occurs between verification and release.
- [ ] Confirm `PUBLISHED` and separately retrieve the four POMs, three binaries and six classifier JARs from public Central. Check their digests and signatures against the approved manifest and public key. Record the public URLs and the verification time.
- [ ] Run the REL-06 consumer on Ubuntu and Windows with new empty caches and ordinary Central resolution. No private repository, custom mirror, local installation, SpanCase source tree or credentials are available. Verify the two named behavioural tests and dependency tree again.
- [ ] Only after successful public verification, publish the GitHub release and update the [root README](README.md), [customer example](examples/customer-lookup/README.md), release notes and applicable website guides. Show copyable Maven snippets for both test dependencies, prerequisites and the tested release. Distinguish adding SpanCase to an existing application from cloning the runnable example.
- [ ] Retain the [0.1.0 source installation path](docs/releases/0.1.0.md) and record any migration steps. Update the [release checklist](docs/releasing.md), including recovery instructions. Prepare the next development snapshot and restore SCM `HEAD` in a separate PR.

**Implementation guidance**

- Reconcile the version, matching POMs and `v0.2.0` SCM metadata with the release PR and the deployment record. Keep draft announcements unpublished. If the selected version changes, regenerate every version-specific check and requalify the new candidate.
- A maintainer compares the Portal ID and release record before selecting Publish. Monitor `PUBLISHING` through `PUBLISHED`. During propagation, retry public retrieval with a bounded wait and backoff. On timeout, report the affected coordinates and check status before any further action. Keep the announcement on hold.
- Verify public consumption using a clean environment without publisher settings. Copy the exact documentation dependency declarations into the fixture or compare them automatically. Include the JUnit engine prerequisite. Confirm the published producer version on a new synthetic recording and replay the historical fixture without rewriting it.
- Follow [Central's immutability policy](https://central.sonatype.org/publish/requirements/immutability/). After an interruption, check the current Portal state for the recorded deployment ID before resuming. Never move a released tag or overwrite published coordinates. If released bytes are defective, document the impact and qualify a new corrective version.

| Last confirmed state | Recovery action |
| --- | --- |
| Upload interrupted, no ID recorded | Find the deployment by name, version and SHA in the Portal. Resolve uncertainty before another upload. |
| `FAILED` | Review the validation errors. Drop the failed deployment where appropriate and qualify the correction. |
| `VALIDATED` | Repeat the pre-publication checks against the recorded ID, including verification of any tag already pushed. If any bytes change, discard the old candidate and repeat qualification. |
| `PUBLISHING` | Monitor the same deployment. Never submit another publication request while the first is in progress. |
| `PUBLISHED` but the consumer fails | Check propagation, repository configuration and artifact integrity. Hold the announcement and issue a new version if the artifacts are defective. |

**Verification** — Rehearse an interruption after the tag push without publishing. Confirm that the matching annotated tag allows resumption, while a lightweight tag, wrong commit or conflicting deployment blocks it. For the actual release, provide the release URL, annotated tag target, Portal status, digest comparison and clean public-consumer job links for both platforms. Have a maintainer follow the README in a fresh directory. Treat the epic as incomplete until that independent installation passes.

### Epic 9 completion criteria

- [ ] REL-01 through REL-07 have verification evidence. The project controls the documented namespace and can rotate signing and publishing credentials.
- [ ] One immutable release is publicly resolvable from Central. The approved source SHA, release tag, Portal deployment and verified artifact bytes correspond.
- [ ] A developer can add two test dependencies, run a passing lookup and detect a duplicate without building SpanCase from source. The public instructions reproduce that result.
- [ ] Routine builds remain independent of release credentials. A maintainer can rehearse the next release, inspect a failure and resume safely without duplicating an upload or changing an existing release.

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

### SPAN-20 — Check requested and response-reported model and provider identities

**Status** — Proposed · Future work

As an engineer responsible for a Java agent, I want to constrain both the model my application requests and the identity a gateway or provider reports in its response, so I can detect an unapproved destination or revision even when the final answer is correct.

**Depends on:** SPAN-7, SPAN-12. Verify with the SPAN-9, SPAN-11, SPAN-13, SPAN-15 and SPAN-16 integrations.

**Related work** — SPAN-19 improves comparison of provider-specific request settings. SPAN-20 evaluates a single execution without requiring a baseline. SPAN-21 covers attempts and fallback decisions reported by a gateway. Identity checks work without that metadata.

**Estimate** — Retain 3–5 engineering days for request-side contracts and tests. Estimate response capture, exact-version checks and compatibility work after the evidence mapping in step 1. Include both identity paths in this story.

#### Problem and scope

A support agent returns the correct customer name. In one run the primary call fails and the application explicitly tries a second provider. In another run the application makes one request to its usual gateway alias and the response names a different model. In either case, counting the first requested target once misses what happened next.

| Question | Evidence | What to check |
| --- | --- | --- |
| What did the application ask for? | Target on each observed `MODEL_REQUEST` start | Approved targets, retries and attempt budgets |
| What did the service report? | Identity fields explicitly supplied with each `MODEL_RESPONSE` | Approved reported providers or pairs, missing metadata and response counts |
| Which exact version did the service identify? | An explicit snapshot or revision associated with the reported model | Optional version pin, independent of literal label matching |
| Which infrastructure actually processed the data? | Outside the contract boundary | Consult independent gateway or provider controls and audit evidence |

An **alias** is a name such as `small` that may point to different versions over time. An **exact version** is a specific snapshot or revision the reporting service identifies as such. A request for `support` can legitimately yield `provider-a/small` and snapshot `rev-17`. Tomorrow the same pair might refer to `rev-18`. A team approving the pair accepts either revision. A team pinning `rev-17` needs evidence that identifies the revision.

Compare labels literally. A returned `small` label can satisfy a label rule even if it echoes the request. A dated-looking label alone cannot establish a version. A difference between request and response can reflect ordinary alias resolution. Neither equality nor a difference establishes whether a fallback occurred.

These post-run checks assess reported evidence. They cannot certify the serving backend, processing region, data residency, spend, hidden retries, weights, quantisation or exact runtime build.

#### Proposed Java API

Add explicit selectors to [Contracts](spancase-core/src/main/java/dev/spancase/core/contract/Contracts.java) and an immutable `ModelId` pair. The examples use static imports from `Contracts` and `java.util.Set`. All identities are synthetic. These are proposed additions beyond 0.1.0.

For application-managed failover, check the requested targets.

```java
var primary = new ModelId("provider-a", "small");
var fallback = new ModelId("provider-b", "large");

var requestRules = of(
    count("primary-once", requestedModel(primary), 1, 1),
    allowRequestedModels("approved-requests", Set.of(primary, fallback)),
    atMost("fallback-budget", requestedModel(fallback), 1),
    atMost("total-budget", modelCalls(), 2));
```

For a gateway that accepts one alias, hold the outgoing request fixed and check the response separately.

```java
var alias = new ModelId("gateway", "support");

var gatewayRules = of(
    require("request-alias", requestedModel(alias)),
    atMost("one-attempt", modelCalls(), 1),
    require("response-present", modelResponses()),
    allowReportedModels("approved-responses", Set.of(primary, fallback)));
```

Use `Set.of(primary)` for a strict reported-pair policy. Use `allowReportedProviders` when the provider alone matters. Neither policy enforces a reason for switching. A fallback permitted only after a particular failure needs a separate check of the failure and sequence.

For a team that must pin a snapshot, add a separate rule. The proposed immutable `ModelVersion` binds the revision to the reported provider and label. A revision string can recur across unrelated models.

```java
var pinnedRules = of(
    require("response-present", modelResponses()),
    allowReportedModels("approved-pair", Set.of(primary)),
    allowReportedVersions("approved-snapshot",
        Set.of(new ModelVersion(primary, "rev-17"))));
```

The pair rule gives a separate diagnostic for an unapproved reported identity. The version rule checks all three fields on the same response. Keep the presence and pair checks and omit the version rule when a moving alias is acceptable.

#### Acceptance criteria

**Selection and counting**

- [ ] **AC-01** — `requestedProvider(name)` and `requestedModel(ModelId)` select `MODEL_REQUEST` starts. `reportedProvider(name)` and `reportedModel(ModelId)` select response events using only reported fields. Support `require`, `prohibit`, `count`, `atMost` and `before`. Compare exact case-sensitive labels. Preserve provider boundaries, aliases and version suffixes.
- [ ] **AC-02** — `allowRequestedProviders`, `allowRequestedModels`, `allowReportedProviders` and `allowReportedModels` check every event on their respective side. A/small and B/large permit neither A/large nor B/small. An allowlist alone passes on zero relevant events. An empty set forbids all relevant events, including ones with hidden identity.
- [ ] **AC-03** — Count each `MODEL_REQUEST` with outcome `STARTED` once, including failed attempts, explicit retries and unresolved starts. Preserve `modelCalls()`. Count each `MODEL_RESPONSE` once with the proposed `modelResponses()`, even if its identity is missing. A `MODEL_ERROR` supplies no response. Test no calls, an error without a response, and a successful response without identity as distinct cases. Use `noModelErrors` separately if any failed attempt must fail the scenario.
- [ ] **AC-04** — Reject null identities, invalid or blank labels, null sets and null entries at declaration. Copy sets defensively. Mutating caller-owned sets must leave both evaluation and fingerprints unchanged.

**Evidence and diagnostics**

- [ ] **AC-05** — A visible provider suffices for a provider rule. A visible field inconsistent with every permitted pair proves a violation. If an absent, withheld or unusable field could change the result, return `NOT_EVALUATED` with `CONTRACT_EVIDENCE_UNAVAILABLE` and a specific identity gap. A reported name alone cannot establish a provider/model pair. Never fill a missing response field from the request or vice versa.
- [ ] **AC-06** — A definite violation takes precedence over an evidence gap in the same rule. Report both findings in execution order. Other rules still evaluate. Reserve `SKIPPED` for explicit opt-out.
- [ ] **AC-07** — Use stable IDs, proposed findings `MODEL_NOT_ALLOWED` for a disallowed pair and `PROVIDER_NOT_ALLOWED` for a disallowed provider, and gap `MODEL_IDENTITY_UNAVAILABLE`. Reuse count, presence, prohibition and ordering findings. Identify the evidence source, missing field(s), event kind and sequence where applicable. Never invent a reference for an absent event.
- [ ] **AC-08** — Honour the capture policy independently for each field. Do not enable payload capture to make a rule pass. Synthetic markers for hidden values must be absent from recordings. Diagnostics, JUnit reports and approval summaries must omit raw identities, allowlists, endpoint URLs, credentials and payloads, including when a visible value is rejected.

**Integration and compatibility**

- [ ] **AC-09** — Equivalent evidence produces equivalent results in fresh capture, a reloaded recording and completed replay. Historical recordings remain readable. Where reported evidence was never recorded, the corresponding rule stays inconclusive if the missing field matters. Replay cannot discover a current route. Preserve strict request matching and retry identity.
- [ ] **AC-10** — JUnit fails by default on `FAILED` and `NOT_EVALUATED`. Explicit approval re-evaluates the stored candidate under the current policy. A failed, inconclusive or skipped rule blocks promotion and leaves the baseline pointer unchanged, even after a live pass.
- [ ] **AC-11** — With an allowlist alone, switching between permitted requested pairs can yield `MODEL_REQUEST_DRIFT` while the contract passes. Changing only reported identity can fail the response policy without request drift. Neither contract needs a baseline. Do not introduce a new drift classification here.
- [ ] **AC-12** — Fingerprints distinguish request versus response, selector type, labels, bounds and pair membership. Set order has no effect. Preserve fingerprints of existing declarations and read existing approved baselines without regeneration.
- [ ] **AC-13** — Add credential-free adapter tests and a [behavioural contracts walkthrough](docs/behavioral-contracts.md) covering explicit failover, a silent gateway switch and withheld metadata. Include a strict and a fallback-permitting policy, identical final answers, safe diagnostic excerpts, commands for both shell families and the visibility limits above.
- [ ] **AC-14** — `tool(name)`, `toolCalls()`, `operation(name)` and `modelCalls()` continue to match only `STARTED` events. Add regression tests for successful calls, failed calls and explicit retries for both models and tools. Each matching attempt counts once. Its response, result or error adds nothing to that count. For a failed model attempt followed by a successful retry, assert that `modelCalls()` counts two attempts and `modelResponses()` counts one response.

**Aliases and exact versions**

- [ ] **AC-15** — Preserve the permitted, valid returned label verbatim for `reportedModel` and `allowReportedModels`. Keep an optional reported revision separate. Accept a dedicated version field or a returned identifier whose exact snapshot semantics the adapter can document. Never derive a revision from punctuation, a date pattern, the requested model, a local alias map or the current provider catalogue.
- [ ] **AC-16** — `allowReportedVersions` compares each response with the configured set of exact provider, label and revision triples using AC-02 through AC-08. If no triple can match the visible fields, fail with `MODEL_VERSION_NOT_ALLOWED`. If a triple remains possible but version evidence is absent, withheld, ambiguous or unusable, report `NOT_EVALUATED` with `CONTRACT_EVIDENCE_UNAVAILABLE` and gap `MODEL_VERSION_UNAVAILABLE`. Identify missing provider or label through the identity gap. A label-only rule remains evaluable without a revision.
- [ ] **AC-17** — Reuse immutable set validation, stable fingerprints, redaction and promotion rules for version pins. Changing only the pin changes its fingerprint. Changing only the reported revision can fail a pin while label rules pass. Prove this in live synthetic capture, storage and completed replay. A historical alias acquires no new revision during replay. Include the alias-only and version-pinned alternatives in the walkthrough.

#### Implementation guidance

1. **Map the evidence before extending the DSL.** Record the source, privacy category, missing-value behaviour and replay representation for each field. The [event target](spancase-core/src/main/java/dev/spancase/core/event/ExecutionEvent.java) records the requested provider and name. The terminal event carries that same target. [ChatPayloads](spancase-langchain4j/src/main/java/dev/spancase/langchain4j/ChatPayloads.java) can capture `response.modelName()` when permitted. It does not establish a serving provider. Verify the provenance of each supported mapping with a fixture whose reported values differ from the request.
2. **Keep the adapter boundary explicit.** Map only documented response fields. Where needed, let a gateway adapter supply an opt-in extractor for the two reported labels and an independently optional revision. Leave unsupported fields unavailable. Never copy arbitrary headers or metadata, infer a provider from a name, or promote an SDK default to evidence. Keep SDK types outside core. Preserve the request target, input profile and matching rules. Prefer a small optional representation for reported fields that survives recording and replay. If a format change is needed, document versioning, redaction and backward compatibility in an ADR before changing the writer. Test a pre-change recording.
3. **Extend the core selectors.** Give each selector an explicit event filter. Keep the `STARTED` filter for existing call selectors, restrict requested identities to `MODEL_REQUEST` starts and evaluate reported identities and `modelResponses()` only on `MODEL_RESPONSE` events. Apply the filter before checking for missing evidence. Represent provider/model pairs structurally, validate labels and use only evidence retained by the capture policy.
4. **Preserve uncertainty.** The current `Calls` predicate returns a boolean. Introduce an internal result with three possibilities — match, no match and unknown. Keep existing selectors on their current two definite outcomes. A visible mismatch rules out a pair. If all visible fields agree and a required field is missing, that pair remains possible. Do not reconstruct hidden labels from unrelated payloads, the opposite side of the exchange, client defaults or previous attempts. A withheld input profile alone does not invalidate two visible identity fields.
5. **Evaluate counts as a range.** Let `k` be confirmed matches and `u` ambiguous events on the selected side. The possible count is `[k, k + u]`. Pass if the entire interval satisfies the rule, fail if the intervals are disjoint and report insufficient evidence otherwise. For example, one confirmed match and one ambiguous request satisfy `require`, leave exactly one undecidable and satisfy `atMost(..., 2)`. A second confirmed match already breaks the one-call budget. Preserve `REQUIRED_CALL_MISSING` and `PROHIBITED_CALL` for their respective rules.
6. **Keep ordering strict.** For each known dependent call, look only at earlier prerequisites. A confirmed earlier match satisfies the rule. A possible earlier match alone leaves it undecidable. No possible earlier match yields `PREREQUISITE_MISSING`. An ambiguous dependent matters only when it could breach ordering. Test both selector positions and preserve existing behaviour for fully known events.
7. **Reuse reporting and approval.** Extend [ContractResult](spancase-core/src/main/java/dev/spancase/core/contract/ContractResult.java) and exhaustive switches. Canonically sort declarations for fingerprinting. Apply [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md) and the existing [approval workflow](docs/junit-scenarios.md#approve-a-baseline). Verify stored evidence after redaction.
8. **Exercise both routing paths.** Script local delegates. Give application failover a separate logical operation because the [adapter](docs/langchain4j-capture.md#identity-and-scope) fixes a retry group's target. Test same-target retries separately. For gateway routing keep the request, final answer and tool calls fixed and vary only the response metadata. Use core fixtures for partial evidence and real adapter capture for both routing paths. No live credentials or network calls are needed.
9. **Preserve the meaning of each field.** Document what the source guarantees for the reported name and version. A documented snapshot identifier may supply both the literal label and revision when policy permits both uses. Never strip a suffix to reconstruct an alias. If only a label is available, leave the revision unavailable. Coordinate the optional metadata representation with SPAN-21.
10. **Protect shared identifiers.** Apply [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md#processing-order) to the source value, every copy and every derived representation at capture and on read. If retaining a label would disclose a prohibited revision, withhold the shared identifier even when label capture is enabled. Never reconstruct a redacted revision from another representation. Keep independently permitted fields available and raw versions out of diagnostics.

#### Minimum regression matrix

Use A/small as primary and B/large as approved fallback. Evaluate `requestRules` for application-managed failover. Counts refer to attempts.

| Observed requests | Expected result |
| --- | --- |
| A/small succeeds | All four rules pass |
| A/small fails, B/large succeeds | Same answer as the first case. All four rules pass |
| A/small fails, C/large succeeds | Same answer and primary count. Only `approved-requests` fails at the second request |
| A/small fails, A/large succeeds | Pair allowlist fails. A separate provider-only allowlist containing A and B passes |
| A/small fails, A/small retries successfully | `primary-once` fails with `TOO_MANY_CALLS`. Total budget passes |
| A/small, B/large, B/large | Both fallback and total budgets fail at the third request |
| A/small followed by B with name withheld | Primary count and total budget pass. Pair allowlist is `NOT_EVALUATED`. A provider-only allowlist containing A and B passes |
| A/small followed by a fully unresolved request | Primary count and pair allowlist are `NOT_EVALUATED`. The aggregate two-call budget passes |
| C/large followed by an unidentified request | Pair allowlist fails and retains the gap on the second request |
| No model requests | `primary-once` fails with `TOO_FEW_CALLS`. Both upper bounds and the allowlist pass |

For the gateway fixture, use `gatewayRules` with one request to the same alias unless stated otherwise. The strict variant permits only A/small. All successful responses contain the same customer name.

| Reported evidence | Expected result |
| --- | --- |
| A/small | Both policies pass |
| B/large | Fallback policy passes. Strict policy fails at `MODEL_RESPONSE` with `MODEL_NOT_ALLOWED` |
| C/large or A/large | `approved-responses` fails under both policies. Request checks pass |
| Only the name small | Response presence passes. Pair rules and a separate provider allowlist are `NOT_EVALUATED` |
| Only provider B | Provider allowlist containing B passes. Fallback pair policy is `NOT_EVALUATED`. Strict pair policy fails |
| Neither field retained | Presence passes. Pair policy is `NOT_EVALUATED`. Default JUnit fails and promotion is blocked |
| Error without a response | `response-present` fails with `REQUIRED_CALL_MISSING`. The reported allowlist passes on zero responses |
| Two responses, first C/large and second unidentified | Evaluate the reported allowlist alone. It fails at the first response and records the gap at the second |

For `pinnedRules` use one response per row. The request and final answer never change. A denotes `provider-a`.

| Reported label and revision evidence | Pair rule | Version rule |
| --- | --- | --- |
| A/small and `rev-17` | Pass | Pass |
| A/small and `rev-18` | Pass | Fail at the response |
| A/small, only the alias returned | Pass | `NOT_EVALUATED` |
| A/small, `rev-17` withheld in storage | Pass | `NOT_EVALUATED` on stored evidence, promotion blocked |
| B/small, revision missing | Fail | Fail because the provider excludes every allowed triple |
| A/small-rev-17, no documented revision | Fail against A/small | Fail because the literal label differs |

Also configure the literal pair A/small-rev-17 and pin `rev-17`. With the same label and no separate version evidence the pair now passes and the version rule is `NOT_EVALUATED`. Check a documented snapshot identifier separately using the full identifier as the configured revision.

#### Verification

- Run the core matrix, adapter capture, JUnit failure and promotion tests with synthetic data. Assert all non-passing rule IDs, findings and event references. Reopen candidates from disk and compare the baseline pointer before and after each rejected update.
- Change only the explicit fallback from B/large to C/large. Then change only the reported pair behind a fixed alias. In each case confirm the answer and request count stay constant and the intended rule alone fails. Withhold the response fields and verify the distinct evidence gap. Assert these outcomes inside passing regression tests.
- Keep the alias fixed and change only the reported revision. Remove the revision next. Assert the pin goes from passing to a definite violation to insufficient evidence while the pair still passes. Reopen the recording without the original adapter and verify that the decision depends only on retained evidence.
- Test a documented snapshot where `small-2026-12-15` supplies both label and revision. Pin that exact identifier for both fields and allow the reported provider. With both fields permitted, the pair and pin pass. Permit the label but withhold the revision, then confirm neither representation appears in the new recording or diagnostics. Both rules return `NOT_EVALUATED` while the provider-only rule passes. Reopen under a looser policy and verify neither value reappears.
- Run `./mvnw verify` or `.\mvnw.cmd verify` from the repository root. Confirm the existing customer workflow, historical replay and fingerprint tests pass alongside the new tests on Ubuntu and Windows. Include the exact focused command and sanitised results in the PR.

### SPAN-21 — Check gateway-reported attempts and fallbacks

**Status** — Proposed · Future work

As an engineer running a Java agent through a model gateway, I want to limit the attempts the gateway reports and check whether it used a fallback, so that one successful application call cannot hide a breach of our routing policy.

**Depends on:** SPAN-20 for response selection and the adapter evidence mapping. Reuse SPAN-7, SPAN-9, SPAN-11, SPAN-12, SPAN-13, SPAN-15 and SPAN-16. Gateway rules work without a version pin.

**Initial estimate** — 3–5 engineering days after the response evidence representation is agreed. Includes a synthetic adapter fixture, integration tests and documentation. Re-estimate if a recording schema change is required.

#### Problem and scope

The application asks its gateway for `support` once. It receives the expected name, `Example Customer`, from an approved model. The gateway reports three attempts. A one-call application budget passes. A two-attempt gateway budget should fail on the response that disclosed the extra work.

| Question | Evidence | Unit |
| --- | --- | --- |
| How often did the application call the model? | `modelCalls()` | Observed `MODEL_REQUEST` starts in this execution, including explicit retries |
| How many attempts did the gateway report for this call? | Proposed `atMostGatewayAttempts` | One total per `MODEL_RESPONSE`, including the initial attempt |
| Did the gateway report a fallback? | Proposed `prohibitGatewayFallback` | One explicit boolean per response |
| Was the reported destination permitted? | SPAN-20 `allowReportedModels` | Provider and model label on the same response |

A second attempt can reuse the same destination or reach another provider serving the same model label. An alias can also resolve to a different label on the first attempt. Keep these observations separate. The count alone cannot identify the route. The final provider and model cannot establish the full sequence of attempted destinations.

**Boundary** — Support sequential, non-streaming responses with documented metadata. Exclude hidden activity a gateway does not report, failed-call metadata on `MODEL_ERROR`, per-hop route reconstruction, aggregation across nested gateways, cost estimates and runtime enforcement. Do not issue extra network requests. A test can assess what the gateway reported, with no guarantee that every internal hop was disclosed.

#### Proposed Java API

The following example uses static imports from [Contracts](spancase-core/src/main/java/dev/spancase/core/contract/Contracts.java), `java.util.Set` and SPAN-20’s proposed `ModelId`. These APIs are proposed for a future release. All labels are synthetic. The single-turn policy below permits up to two reported attempts, requires the primary as the final destination and rejects a reported fallback.

```java
var alias = new ModelId("gateway", "support");
var primary = new ModelId("provider-a", "small");
var alternate = new ModelId("provider-b", "small");

var strict = of(
    require("requested-alias", requestedModel(alias)),
    atMost("application-budget", modelCalls(), 1),
    require("response-present", modelResponses()),
    allowReportedModels("approved-destination", Set.of(primary)),
    atMostGatewayAttempts("gateway-budget", 2),
    prohibitGatewayFallback("no-fallback"));
```

To allow either final destination within the same budget, remove `no-fallback` and change `approved-destination` to `Set.of(primary, alternate)`. The revised policy permits direct routing to either destination too. It makes no assertion about which failure justified a switch. Retain `no-fallback` when the absence of a fallback must itself be evidenced.

#### Acceptance criteria

**Capture and meaning**

- [ ] **AC-01** — Capture two independently optional values on the corresponding `MODEL_RESPONSE`, a total attempt count and a fallback flag. Preserve the requested target and SPAN-20's reported identity and version. Enabling an identity rule must never implicitly enable gateway metadata capture.
- [ ] **AC-02** — Define attempts as a positive integer in `[1, Integer.MAX_VALUE]` for the one gateway request that produced this response. A documented retry count excluding the initial attempt may be converted using checked addition. Zero retries becomes one attempt. Reject negative retries, zero total attempts, fractional values, overflow and unsupported encodings as unusable evidence. Never clamp, round or default to one.
- [ ] **AC-03** — Preserve explicit `true`, explicit `false` and unavailable fallback evidence. Accept only a documented indicator of actual fallback use. Record the source definition in the adapter guide, including whether a provider-only switch counts. A configured fallback option, changed label, provider switch, count greater than one or second application call cannot supply the flag. A fallback flag alone cannot supply an attempt count.
- [ ] **AC-04** — Preserve the distinction between application attempts and gateway attempts. One observed call with three reported attempts yields one start and one response. An application error followed by a successful application retry yields two starts and one response. Never synthesise invocation IDs, retry groups, events, timings or tool calls from gateway metadata.

**Contract evaluation**

- [ ] **AC-05** — `atMostGatewayAttempts(id, limit)` rejects a limit below one at declaration. Evaluate each response independently. Equality passes. Each total above the limit produces `GATEWAY_ATTEMPTS_EXCEEDED` at that response. Two responses reporting two attempts each pass a limit of two. Do not add the counts together.
- [ ] **AC-06** — `prohibitGatewayFallback(id)` passes for an explicit `false` and emits `GATEWAY_FALLBACK_PROHIBITED` for each explicit `true`. Evaluate independently of the count and destination. A permitted destination cannot override a prohibited fallback. An unapproved provider can fail SPAN-20 even if fallback is explicitly false.
- [ ] **AC-07** — With no responses, both per-response rules pass on an empty set. Use `require("response-present", modelResponses())` to demand a response. A model error has no gateway response evidence to evaluate. Use `noModelErrors` separately to reject application failures, including recovered failures. Never attribute a successful retry's metadata to an earlier error.
- [ ] **AC-08** — For each response, missing, withheld, invalid, ambiguous or unsupported evidence yields `CONTRACT_EVIDENCE_UNAVAILABLE` for the affected rule, with `GATEWAY_ATTEMPTS_UNAVAILABLE` or `GATEWAY_FALLBACK_UNAVAILABLE`. A direct provider response in a mixed run is also subject to these rules. Do not silently skip it. Usable fields and unrelated rules remain evaluable.
- [ ] **AC-09** — A rule with gaps alone is `NOT_EVALUATED`. A definite breach makes that rule `FAILED` even when another response lacks evidence. Keep every breach and gap in observed order with the correct response sequence and kind. Reserve `SKIPPED` for deliberate opt-out.

**Integration and compatibility**

- [ ] **AC-10** — Opt in separately to retaining each field. Honour [ADR-007](docs/ADR/ADR-007-privacy-and-redaction.md). No rule enables broader capture. Keep raw headers, provider payloads, rejected values, secrets, URLs and routing identifiers out of findings, reports and logs. Confirm excluded data stays out of recordings with synthetic markers.
- [ ] **AC-11** — Equivalent retained evidence gives identical findings on a fresh run, a recording reloaded from disk and completed offline replay. A historical response without these fields stays readable. Newly applied rules return the relevant gap. Replay must never contact a gateway or infer missing metadata from current configuration. Preserve strict matching, existing event counts and prior contract fingerprints.
- [ ] **AC-12** — Use stable declaration fingerprints that reflect rule type, ID and configured limit, independent of observed values. JUnit fails by default on `FAILED` or `NOT_EVALUATED`. Approval checks the saved candidate again. A failed, inconclusive or skipped rule blocks promotion and preserves the existing pointer even after a live pass.
- [ ] **AC-13** — Add a credential-free walkthrough to the [contracts guide](docs/behavioral-contracts.md). Show the same answer and application count with different gateway totals, a provider change retaining the same label, and missing metadata. Identify the faulty response, explain the limit of each assertion and provide tested shell and PowerShell commands.
- [ ] **AC-14** — Withholding an optional gateway count or fallback flag must leave an otherwise complete model response replayable. Offline replay reconstructs the same answer. A rule that needs the unavailable field returns `NOT_EVALUATED` with the corresponding AC-08 gap, subject to AC-09 failure precedence. Incomplete data required for reconstruction still fails replay preflight with `RECORDING_PAYLOAD_UNAVAILABLE`.

#### Implementation guidance

1. **Agree the mapping with SPAN-20.** Document the boundary, source field, units, type, indexing, scope and privacy control for each supported value. Keep SDK types in the adapter. Use an opt-in extractor on a synthetic gateway response for the first implementation. If the SDK discards a field, expose that limitation. A client retry setting or maximum-attempts configuration says nothing about actual execution.
2. **Normalise only known semantics.** Model a total as an optional bounded integer and fallback use as an optional boolean. Keep absence distinct from `false`. Use a single reporting gateway per response. Never combine counters from multiple layers. Accept a documented count of retries only when it refers to this completed request. An ordinal, a redirect count or a cumulative session total is insufficient without an explicit equivalence. If two documented sources for the same fact disagree, make that fact unavailable. Retain independent valid fields. Discard malformed input without logging it or turning a successful answer into a model error.
3. **Attach evidence once.** Use the existing [response capture boundary](spancase-langchain4j/src/main/java/dev/spancase/langchain4j/ChatPayloads.java) and the current invocation. Never overwrite [ExecutionEvent.Model](spancase-core/src/main/java/dev/spancase/core/event/ExecutionEvent.java) or its input profile. Keep gateway data out of request fingerprints and tool arguments. Retaining a count must not require storing message text. Store optional gateway evidence on the response separately from the payload used for reconstruction. Withholding metadata must not mark that payload `PARTIAL`. Preserve the [replay preflight](docs/deterministic-replay.md) requirement that selected payloads be `CAPTURED`. Follow the schema decision in SPAN-20 and test old recordings.
4. **Evaluate on responses.** Filter by event kind before inspecting metadata. Reuse [ContractResult](spancase-core/src/main/java/dev/spancase/core/contract/ContractResult.java) to preserve failure precedence and event references. Keep safe identifiers, finding code, event kind, sequence and gap reason. Update exhaustive switches and JUnit formatting. Do not add a new diff category or change `modelCalls()`.
5. **Keep policy explicit.** These rules cover every response in the supplied execution. If an application combines gateways and direct providers, document that an uninstrumented response can make the policy inconclusive. A policy that checks only the final destination needs the SPAN-20 allowlist. A team requiring positive evidence of no fallback must declare both the flag rule and a response requirement. Do not suppress gaps by selecting only responses with metadata.
6. **Build a local demonstration.** Keep the request, answer, tool activity and application turn count constant. Vary the gateway evidence in a scripted delegate. Use the [adapter retry conventions](docs/langchain4j-capture.md#identity-and-scope) for the separate application retry case. For approval tests, reload the stored candidate and follow the [existing baseline workflow](docs/junit-scenarios.md#approve-a-baseline).

#### Minimum regression matrix

Use `strict` above. Each row has one request to `gateway/support`, one response and the same final answer, except the error case. A and B stand for `provider-a` and `provider-b`. “Missing” includes a field withheld by capture policy. Assert the **complete** set of non-passing rules.

| Reported destination | Attempts | Fallback used | Expected result |
| --- | ---: | --- | --- |
| A/small | 1 | false | All pass |
| A/small | 2 | false | All pass at the limit, still one application call |
| A/small | 3 | false | Only `gateway-budget` fails |
| A/small | 2 | true | Only `no-fallback` fails, even though the final pair is unchanged |
| B/small | 2 | true | `approved-destination` and `no-fallback` fail. The two-destination policy passes |
| B/small | 1 | false | Only `approved-destination` fails. Do not infer a fallback |
| A/small | 2 | Missing | Only `no-fallback` is `NOT_EVALUATED` |
| A/small | Missing | false | Only `gateway-budget` is `NOT_EVALUATED` |
| A/small | Invalid total of zero | true | `gateway-budget` is `NOT_EVALUATED` and `no-fallback` fails |
| A/small | Missing | Missing | Both gateway rules are `NOT_EVALUATED` |
| Provider withheld, label small | 1 | false | Only `approved-destination` is `NOT_EVALUATED` |
| Model error, no response | — | — | Only `response-present` fails, with no fabricated response reference |

Use isolated rules for the following cases so the one-turn application limit does not obscure the result.

| Additional fixture | Expected result |
| --- | --- |
| Two observed starts, first fails, second reports two attempts and no fallback | `modelCalls()` counts two, `modelResponses()` counts one. The gateway limit of two passes. `noModelErrors` fails on the original error |
| Two responses with totals 2 and 2 | Both satisfy a per-response limit of two |
| Three responses with totals 3, missing and 4 | Budget `FAILED` with breach, evidence gap and breach in sequence |
| Documented total 2 and retry count 0 for the same request | Conflicting totals make the count unavailable. A separately reported false flag still passes |
| Complete response retains a count of two but withholds the fallback flag after a live pass | Offline replay completes. The budget passes. `no-fallback` is `NOT_EVALUATED` with `GATEWAY_FALLBACK_UNAVAILABLE`. Approval preserves the old pointer |
| Complete response retains an explicit false flag but withholds the count | Offline replay completes. `no-fallback` passes. `gateway-budget` is `NOT_EVALUATED` with `GATEWAY_ATTEMPTS_UNAVAILABLE` |
| Required response content is `PARTIAL` with both gateway fields present | Replay preflight rejects the recording with `RECORDING_PAYLOAD_UNAVAILABLE` before the first substitution |

#### Verification

- Run unit tests for limit validation, exact bounds, malformed input, conflicting sources, checked conversion and absent versus explicit false. Inject a synthetic marker into an invalid value. Confirm it never appears in persisted evidence or diagnostics.
- Run the matrix through the core evaluator and representative cases through LangChain4j, JUnit, storage, replay and approval. Assert rule IDs, statuses, codes and references. Compare the pointer before and after rejected updates. Test a historical fixture without rewriting it.
- In the passing two-attempt fixture, change only the gateway total to three. Confirm that the answer and application budget still pass and only `gateway-budget` fails. Restore two, remove only the flag and confirm the default JUnit failure now cites insufficient evidence. Keep both negative cases as passing tests of the expected findings.
- Run `./mvnw verify` or `.\mvnw.cmd verify` from the root. Repeat with `-o` after caching dependencies. Include focused commands, fresh Surefire results on Ubuntu and Windows and a sanitised comparison of application calls, reported attempts and contract results in the PR. No live account, token or billable call is required.

## Risks to track

- **Recording size.** The store reads fixtures into memory. Consider configurable limits on total bundle bytes, event count, individual payload bytes and aggregate external payload bytes in a future storage story.

- **Interaction identity under divergent trajectories:** If the agent skips or repeats calls, choosing the “next” recording by sequence can feed the wrong result. Resolve in SPAN-3 before schema and adapter implementation.
- **Framework IDs and replay substitution:** Tool-call IDs may be generated by the model/framework and referenced in follow-up messages. Resolve translation requirements in SPAN-2/SPAN-3.
- **Redaction versus replayability:** Use the [ADR-007 scenarios](docs/ADR/ADR-007-privacy-and-redaction.md#validation-evidence) to check that missing evidence cannot hide drift, establish a tool match or satisfy a contract.
- **Single-run diff confidence.** The [0.1.0 limitations](docs/releases/0.1.0.md#known-limitations) explain that one live trajectory can be noisy. Consider multi-run aggregation after initial adoption.
