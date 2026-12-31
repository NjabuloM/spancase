# SpanCase release checklist

Use this checklist on the exact commit proposed for a release. [SpanCase 0.1.0](https://github.com/NjabuloM/spancase/releases/tag/v0.1.0) is the latest stable source release. Reserve `0.1.1` for corrective changes to that release. Development on `main` uses `0.2.0-SNAPSHOT` with the SCM tag set to `HEAD`.

For a release, replace `<version>` below with the intended version without the `-SNAPSHOT` suffix. To check a development build, use only section 2 and pass the full snapshot version to the artifact checker.

## 1. Review the candidate

- [ ] Start with a clean checkout and record the full commit SHA. Check the remote for an existing tag using `git ls-remote --tags origin "refs/tags/v<version>"`. Never move an existing release tag.
- [ ] Confirm the [parent](../pom.xml), three library POMs, example parents and [dependency snippets](../examples/customer-lookup/README.md#use-the-example-in-another-maven-project) agree on the intended group and version. Keep versioned instructions for past releases intact. Set the parent SCM tag to `v<version>` and check contributor and Apache-2.0 metadata. Keep the development spike separate.
- [ ] Before any Central staging, follow [ADR-008](ADR/ADR-008-maven-publishing-identity.md#before-staging). Confirm the release publisher can publish to `dev.spancase` under **Spancase** and repeat the four coordinate checks for the target version. Stop if ownership or availability remains uncertain.
- [ ] Review [compatibility and migration](releases/0.1.0.md#recording-compatibility), known limitations and the [security guide](security.md). Check the commit history for API, adapter, schema, redaction and matching changes. Do not edit historical producer versions or regenerate fixtures to silence failures.
- [ ] Review the files in the proposed source archive, including examples and stored recordings. Exclude private material, credentials, local settings, generated fixtures and build output. Check [LICENSE](../LICENSE), [NOTICE](../NOTICE) and any third-party material included in the distribution.

## 2. Qualify the build

Use JDK 21 and the repository wrapper from the root. Start with a fresh Maven repository on a clean runner. The install phase writes to the runner's local repository. It can download build dependencies. The standalone example then runs offline.

The artifact checker defaults to `~/.m2/repository`. For a custom repository, including one configured in `settings.xml`, pass the same `"-Dmaven.repo.local=<absolute path>"` immediately after the wrapper in each Maven command and after `java` when checking the installed libraries.

### Check Maven coordinates

Run both commands from the repository root on the candidate SHA before building or staging. On Windows replace `./mvnw` with `.\mvnw.cmd`. Use the same Maven profiles and settings as the candidate build. Stop if either command fails. Always regenerate the file and keep it out of Git and release artifacts.

```sh
./mvnw -B -ntp org.apache.maven.plugins:maven-help-plugin:3.6.0:effective-pom "-Doutput=target/effective-pom.xml"
java scripts/CheckArtifacts.java --coordinates target/effective-pom.xml
```

The checker compares every reactor project's effective group, its parent reference and direct and managed SpanCase library dependencies with the group selected in ADR-008. It does not contact the Portal or authorise publication.

To exercise the failure path in a disposable checkout, add `<groupId>invalid.example</groupId>` immediately above the module's own `<artifactId>spancase-core</artifactId>` in [its POM](../spancase-core/pom.xml). Repeat both commands. Expect a non-zero exit from the checker naming `spancase-core`, the expected group and the conflicting value. Restore the POM and repeat before proceeding.

### Build and inspect the installed libraries

**Linux or macOS**

```bash
./mvnw -B -ntp clean install
java scripts/CheckArtifacts.java "<version>"
./mvnw -B -ntp -o -f examples/customer-lookup/pom.xml clean verify
```

**Windows PowerShell**

```powershell
.\mvnw.cmd -B -ntp clean install
java scripts/CheckArtifacts.java "<version>"
.\mvnw.cmd -B -ntp -o -f examples/customer-lookup/pom.xml clean verify
```

- [ ] Check the [Linux and Windows jobs](../.github/workflows/build.yml) for the candidate SHA. Investigate skips and failures. Confirm the committed snapshot fixture still replays. The external provider tests are opt-in and can incur charges.
- [ ] Check that Maven installed the parent POM and the three library JARs with their POMs. All examples must be excluded from installation. The [artifact checker](../scripts/CheckArtifacts.java) compares each built JAR byte for byte with its installed copy. It also checks the embedded Maven coordinates, implementation version, license, notice and core recording producer version.
- [ ] Confirm the standalone run uses the installed libraries. Inspect the Surefire report for `CustomerWorkflowTest` and the generated `v2` manifest beneath the example's `target/workflows` directory. Expect `producerVersion` to match the build version, schema `1.1.0`, a rejected wrong-ID candidate and successful offline replay of the approved replacement.
- [ ] Retain the commit, build URLs, OS, JDK and wrapper versions and any deviations with the release review. Review any performance claims using the method below.

## 3. Publish after approval

- [ ] After merge, check the exact main commit again. Repeat qualification if the reviewed tree changed. Confirm release approval and that the tag is still unused.
- [ ] Create an annotated `v<version>` tag on that commit and push only the intended tag. Verify the remote tag resolves to the approved SHA.
- [ ] Draft the GitHub release from the versioned notes. Include the actual date, commit, supported environment and installation path. Use links pinned to the release tag. Test the source download in a clean directory before announcing availability.
- [ ] If distributing binaries separately, verify their origin and checksums and include the parent and library POMs. Confirm registry ownership, signing, source and documentation requirements for the selected destination before any upload. Do not claim Maven Central availability without verifying a clean consumer can resolve the published coordinates.
- [ ] Record the release URL and published checksums, then prepare the next development version in a separate change. For a defective release, document the issue and prepare a new patch version. Preserve existing tags and artifacts.

## Benchmark method

Use the [customer lookup](../examples/customer-lookup/README.md) with identical synthetic data, capture policy, tool stub and contract set on both revisions. Record the commit, CPU, memory, OS, JDK, JVM options and storage type. Separate candidate publication, replay, live verification, comparison and update. Keep fixture creation outside the timed replay interval. Use a fresh execution for every run and unique recording IDs for writes.

For each operation, use a monotonic clock around the operation in the same JVM. Warm up for 10 iterations and measure at least 50 more per fork across three fresh JVMs. Report median and 95th percentile latency, failure count, event count and bundle size. Confirm the resulting events and contract statuses before interpreting timing. Exclude Maven startup, dependency resolution and remote provider variability from library measurements. Label any separate provider measurements with model, settings and request count. No performance guarantees are made for 0.1.0.
