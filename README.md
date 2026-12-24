[![CI](https://github.com/SAP/smart-test-picker/actions/workflows/ci.yml/badge.svg)](https://github.com/SAP/smart-test-picker/actions/workflows/ci.yml)
[![REUSE status](https://api.reuse.software/badge/github.com/SAP/smart-test-picker)](https://api.reuse.software/info/github.com/SAP/smart-test-picker)

# Smart Test Picker

STP records which production classes and methods each test exercises, then uses that map and a Git
diff to select relevant tests. New, changed and unmapped tests are included conservatively. Runtime
coverage describes the observed executions, not every possible path through the application.

The schema-v3 workflow keeps build execution targets separate: inventory, assignment, mapping,
aggregation, join and selection. A fragment is one shard's collection result; the published map is
the validated join of the planned shards. Maps use a compact streaming gzip representation.
Both CLI join modes publish one map containing multiple Maven execution targets or multiple Gradle
Test tasks from the same build tool. Shard-local identity and setup ownership are checked before
publication; equal logical test names in different targets remain separate occurrences.

## Requirements and boundaries

- Java 17 or later. All modules compile against the Java 17 API.
- Gradle 8.0 to below 10.0; inventory/filter differentials cover 8.14, 9.5.1, 9.7.1 and 9.9.1.
- Maven 3.9; preparation is qualified on Maven 3.9.15. Maven 4 is untested.
  Surefire/Failsafe 3.2.5, 3.5.6 and 3.6.1 are qualified; 3.0.0 and 3.1.2 have only a defaults probe.
  2.22.2 is rejected.
- JUnit Platform test execution and a Git checkout at the declared full revision. Configure test
  filters in the build, not Gradle `--tests` or Maven `-Dtest`/`-Dit.test` mapping invocations.
- Supply dependency repositories and prepare production dependencies at the same revision.

Both tools default to **ASM** for schema-v3 mapping; the walkthrough uses that default.
Set `smartTestPicker.coverageCollector=JACOCO` to retain Maven's previous collector.
Only coverage schema 3 is supported. Omitted schema options mean 3; explicit unsupported versions fail.
ASM attaches STP's version-aligned agent automatically and derives scope from production outputs.
A build that instruments no production class is rejected; an individual test with no edges is valid.

JACOCO uses the project's active agent. For v3 mapping, build-tool-managed attachment writes to an
STP-owned file and project JaCoCo reports/checks are skipped. Run normal coverage separately.
A literal project-owned `-javaagent` is not rewritten and may receive partial data. ASM can coexist
with project JaCoCo without its per-test resets. Both collectors retain cross-module production edges.

## Native v3 walkthrough

Follow the [complete Maven, Gradle and CLI walkthrough](docs/native-v3-walkthrough.md) using the
[same small Java/JUnit example](examples/native-v3/) in two isolated consumers. It covers:

- An ordinary build without mapping arguments.
- A revision-bound inventory, public sharder assignment, real ASM collection and CLI publication.
- A committed production change, fresh head inventory and frozen-revision selection.
- Actual selected execution, failure propagation, NONE and nested-test controls.
- A subsequent full build and the CI decision contract.

The walkthrough builds the `0.3.1-SNAPSHOT` development version into a local repository.
The snapshot is not obtained from Maven Central or the Plugin Portal. The CLI writes a
decision; the Maven and Gradle execution commands run the selected tests. Always inspect the
decision status, including `FULL_SUITE`, `BASE_OUT_OF_DATE` and `ERROR`.

## Local development snapshots

This branch builds `0.3.1-SNAPSHOT`. To obtain its artifacts, run from this source checkout:

```sh
./gradlew --no-daemon --no-parallel verifyStpVersionConsistency stageReadinessArtifacts
```

The seven publications are staged in `build/readiness/staging`; nothing is uploaded.
Use that directory as the STP Maven repository and Gradle plugin repository, as configured
in the [native v3 walkthrough](docs/native-v3-walkthrough.md). Its examples use this same
snapshot, including the version-aligned agent and packaged CLI.

For the released version from Maven Central, follow the
[published 0.3.0 instructions](https://github.com/SAP/smart-test-picker/tree/v0.3.0).
Do not mix release and snapshot dependencies in the same STP build.

## Safety and known limitations

Inventory follows the effective provider/Test task selection. An assignment may only narrow it.
Because provider method filters cannot distinguish parameter types, partial overload assignments
are rejected before tests. Disabled observations and unstarted tests under skipped or
assumption-aborted containers count as positive non-execution, including method templates without
invocations. Both collectors record them as `SKIPPED` in schema-v3 fragments without replacing the
outcomes of tests that already ran. Absence alone is not positive non-execution.

Both ASM finalizers absorb missing assigned identities in an otherwise valid completed fragment as
`COLLECTION_FAILED`, with an audit and warning. Those identities remain mandatory while present at
head. Absorption does not repair invalid bindings, unsafe setup evidence or incomplete fragments.
A complete map proves accounting, not perfect causal attribution of asynchronous work.

During ASM collection, an executor or task factory can receive a different task object.
If identity checks or removal by the original reference affect your tests, run the full suite
without the mapping agent and do not use the affected map to skip tests. See
[executor identity limitations](docs/asm-context-propagation.md#executor-identity-and-open-work).

Mapping requires supported single-JVM execution settings. In-JVM parallel tests and shared cached
web contexts are not generally supported. JaCoCo's process-global resets do not isolate concurrent
work. Gradle Kotlin JVM main outputs are supported; Kotlin Multiplatform scope is not. Maven provider
classpath/testClassesDirectory customizations and repeated early lifecycle phases remain limitations.
See [collector boundaries](docs/asm-coverage-mapping-current-state.md).

## Legacy workflows

The older `generateSmartReports generateTestCoverageJson`, Maven `generate-report` / `generate-coverage-map`, and CLI `generate-map` / `merge-maps` commands operate on the legacy
JaCoCo format. Logical schema-2 maps, fragments, selection and synthetic mapping tasks have been removed.
The independent unversioned commands are not substitutes for a v3 inventory/assignment/join pipeline. See the module READMEs before mixing formats.

## Reference and development

- [Configuration reference](docs/configuration-reference.md): every goal, task, property, command and option.
- [Compatibility](docs/compatibility.md), [current development state](docs/current-development-state.md).
- [Gradle](smart-test-picker/README.md), [Maven](smart-test-picker-maven/README.md), [CLI](smart-test-picker-cli/README.md).
- [Core](smart-test-picker-core/README.md), [common](smart-test-picker-common/README.md), [agent](stp-agent/README.md).
- [Map model](docs/coverage-map-model.md), [v3 encoding](docs/v3-map-format.md), [join contract](docs/join-fragments-cli.md).
- [Artifact checks](docs/artifact-versioning.md), [historical records](docs/history/README.md), [changelog](CHANGELOG.md).

Build with `./gradlew build`; run suites with `./gradlew test --rerun-tasks`.
For contribution and security reporting, see [CONTRIBUTING](CONTRIBUTING.md) and the
[security policy](https://github.com/SAP/smart-test-picker/security/policy).

Copyright 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors.
[Apache-2.0 license](LICENSE). Third-party license texts and notices accompany shaded artifacts.
