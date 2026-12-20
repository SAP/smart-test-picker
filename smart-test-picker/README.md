# smart-test-picker (Gradle Plugin)

Gradle plugin for regression test selection. Registers tasks that automate the full pipeline: coverage map generation, test selection, filtered test execution, and HTML reporting.

## Native schema-v3 selection and execution

Set `runtimeSchemaVersion = 3` and the frozen `integrationRevision`, `prBaseRevision`
and `prHeadRevision` in `smartTestPicker`. Place the published map at
`build/test-coverage-map.json`, then run `./gradlew selectTests` followed by a separate
`./gradlew smartTest` invocation. No mapping assignment or collector is attached for
these selection invocations. `mappingTestTasks` bounds the concrete Test targets; an
empty scope includes all supported targets.

`selectTests` generates an executable inventory from the targets' effective filters
and delegates the decision to the common selector. `selectedExecutableTests` retains
each task path; `selectedTests` is a logical compatibility view, not an execution filter.
`smartTest` coordinates the original Test tasks with separate exact method filters.
An identical test name in another target is not selected implicitly. Before execution,
the head revision and each selected identity's membership in the original selection are
checked again. Partial overloaded-method selections fail rather than broaden execution.
`classLevelSelection` applies only to the legacy workflow, not native executable selection.
`NONE` runs no tests; `FULL_SUITE` runs the scoped tasks with their original filters.
The legacy schema-v2 synthetic `smartTest` workflow is unchanged.
Executable results cannot be consumed by that legacy filter path: keep
`runtimeSchemaVersion = 3` for both invocations.
The root coordinates v3 selection even when the plugin is also applied to subprojects;
their legacy `selectTests` and synthetic `smartTest` tasks are disabled for that invocation.

Both invocations support `--configuration-cache --configuration-cache-problems=fail`, including
reuse after a new frozen PR head. The map and inventory are tracked file inputs, so replacing either
at the same path does not reuse an old selection. A selection error removes the previous decision.
Execution revalidates the checked-out head and original target membership on cache hits, and binds
each selected Test task to the requested head. Ordinary Gradle test up-to-date behavior still applies
within an unchanged head; use `--rerun-tasks --no-build-cache` to require test bodies to run again.

Native schema-v3 selection treats a changed Java test source as a whole test family: direct
methods, Jupiter `@Nested` children, siblings and deeper descendants, even when the outer class
has no direct test. An outer fixture can affect every descendant, so this is file-level rather
than changed-method selection. Binary names and parameter signatures stay intact. Shared sources
select each runnable Test task occurrence; production-only changes retain target-specific coverage.
Maps with correct nested identities need no migration or recollection.

## Plugin Coordinates

```groovy
plugins {
    id 'com.sap.oss.smart-test-picker' version '0.3.0-SNAPSHOT'
}
```

Implementation class: `com.sap.oss.smarttestpicker.SmartTestPickerPlugin`

## Configuration DSL

```groovy
smartTestPicker {
    coverageCollector = 'ASM'       // ASM (default) or JACOCO
    revision = providers.environmentVariable('GIT_COMMIT') // fragment revision
    shardId = 'ci-shard-1'          // optional; default: gradle:<mapping task path>
    coverageIncludes = ['com.acme.'] // optional instrumentation package prefixes
    coverageExcludes = ['com.acme.generated.']
    baseBranch = 'main'              // Git branch used as diff baseline (default: 'main')
    maxCommitDistance = 500           // Max commits before map is considered stale (default: 500)
    classLevelSelection = false      // Enable class-level expansion in report (default: false)
    fullSuiteTriggers = [            // Glob patterns that force full suite when matched
        'build.gradle',
        'gradle.properties',
        'src/main/resources/**'
    ]

    // Optional explicit PR mode; all three must be frozen full commit IDs.
    integrationRevision = '...'
    prBaseRevision = '...'
    prHeadRevision = '...'
}
```

## Tasks

The plugin registers the following tasks:

| Task | Type | Description |
|------|------|-------------|
| `generateSmartReports` | inline doLast | Converts `session_*.exec` to `session_*.xml` via JaCoCo |
| `generateTestCoverageJson` | `GenerateTestCoverageJsonTask` | Parses XML reports into `build/test-coverage-map.json` |
| `generateHeadTestInventory` | `GenerateHeadTestInventoryTask` | Discovers exact JUnit identities into `build/head-test-inventory.json` without executing tests |
| `selectTests` | `SelectTestsTask` | Reads map + git diff, writes `build/selected-tests.json` |
| `smartTest` | Gradle `Test` | Runs only selected + unmapped tests via Gradle filter |
| `generateTestReport` | `GenerateTestReportTask` | Produces HTML dashboard + source coverage pages |
| `generateSmartTestCoverage` | Gradle `Test` | Dedicated STP mapping execution; receives exactly one selected collector |
| `generateSmartTestMapping` | lifecycle | In schema 3, runs assigned real Test tasks and aggregation; otherwise runs standalone collection and, for JACOCO, the legacy report/map stages |
| `generateGradleExecutableHeadTestInventory` | `GenerateGradleExecutableHeadTestInventoryTask` | Aggregates schema-3 identities owned by concrete Gradle test tasks |
| `generateGradleExecutableProjectInventory` | `GenerateGradleExecutableProjectInventoryTask` | Produces one project-local executable inventory part |
| `aggregateGradleExecutableCoverage` | `AggregateGradleExecutableCoverageTask` | Validates and joins target-owned schema-3 fragments for one assignment |

## Legacy and schema-v2 standalone workflow

For schema-v3 inventory, assignments, mapping, join and explicit selection, start with the
[complete quick start](../README.md#quick-start-gradle). Every extension property and task is listed
with its default and schema applicability in the [configuration reference](../docs/configuration-reference.md).

### Phase 1: Generate coverage map (on base branch, CI after merge)

This legacy map pipeline requires the `jacoco` plugin and
`smartTestPicker { coverageCollector = 'JACOCO' }`. The standalone ASM default
produces a schema-v2 fragment, not a legacy map for the report tasks below.

```bash
./gradlew generateSmartTestMapping
```

### Phase 2: Select and run impacted tests (on feature branch)

```bash
./gradlew selectTests
./gradlew smartTest
```

### Phase 3: View results

```bash
./gradlew generateTestReport
open build/reports/smart-test-picker/index.html
```

## Task Details

### Coverage collectors

Schema-v3 executable inventory respects each Test task's original selection: class-file
`include`/`exclude` patterns, `filter.includeTestsMatching`/`excludeTestsMatching` patterns
(including wildcards and simple class names), and JUnit Platform tags, tag expressions and
engine filters. Discovery preserves logical method identities, including parameter types;
parameterized invocations share their method identity, and disabled methods remain inventoried.
Two Test tasks can therefore expose different inventories over the same compiled test classes.

Before any assigned Test task runs, mapping rediscovers each target's original selection and
rejects assignments containing identities outside it. Assignment routing may only narrow that
selection; it must not cancel the build's filters. Both discovery and this check support
configuration-cache reuse. Gradle's method filters do not distinguish parameter types: an assignment
must contain all effective overloads of each assigned class/method name. Partial overload assignments
fail before tests, naming the assigned identities and missing overloads; class-based sharding already
keeps these identities together. Do not use command-line `--tests` with executable inventory or mapping;
configure the Test task instead. Tasks not using `useJUnitPlatform()` are unsupported and fail
inventory generation with the task name, without writing a partial inventory. If a selected
test class cannot be loaded from the target's runtime classpath, discovery fails with the
task and class name instead of publishing an empty or partial inventory.

The public Gradle API exposes test patterns but not their matcher. `GradleInventoryMatcher`
isolates the internal `TestSelectionMatcher` and framework-runtime dependencies; real-execution
differentials exercise Gradle 8.14, 9.5.1, 9.7.1 and 9.9.1, including their differing nested-class filter
behavior. Discovery uses the target's JUnit runtime, including the distribution modules that
Gradle 8 supplies when framework dependencies are missing. Gradle 9 no longer supplies those
modules; discovery does not substitute the plugin's own launcher. The running Gradle version decides
the filter semantics. Missing internal APIs or a missing expected filter resource fail closed with
the task, running version and tested versions, never with an unfiltered fallback. Existing root-based
inventory callers retain their previous discovery behavior. Gradle versions below 8.0 and from
10.0 are rejected by this inventory compatibility boundary.

For schema-v3 ASM mapping, an omitted or explicitly empty `coverageIncludes` list means **derive**.
Package prefixes are derived at execution time from compiled production classes, after compilation.
A non-empty list overrides package derivation, but never the production code-source boundary.
Prefixes use the agent's package-prefix syntax (for example `com.acme.`); malformed prefixes fail.

For each mapped Test task, production sources are its runtime classpath intersected with the `main`
classes directories and `jar` archive of Java-plugin projects in the same build. Third-party JARs,
test outputs, test fixtures and custom test source sets are not production sources, even when they
share production package names. The allowlist is written to `asm-production-sources.txt` beside that
task's fragment in `build/stp/coverage/<task>/<shard>/`. Identical production/test output directories,
no production sources, or a default-package production class during derivation fail before tests run.
Kotlin Multiplatform layouts are unsupported; no production scope is inferred for them.

Both v3 mapping and the standalone v2 ASM task require at least one class to be instrumented in the
test JVM. A scope that instruments nothing fails with the agent's diagnostic and no accepted fragment.
This does not prohibit an individual test from having no coverage edges. The v2 task retains explicit
package configuration; automatic production-scope derivation is specific to v3.

Schema-v3 mapping is a live observation, not a reusable build artifact. Project/head inventory,
assigned Test tasks, JaCoCo executable conversion and fragment aggregation always execute and never
restore outputs from the build cache. Their file/value inputs still declare build dependencies.
JaCoCo mapping sessions are cleared before each assigned Test execution. Ordinary builds without
v3 mapping retain normal test up-to-date/cache behavior. Inventory generation checks the actual
workspace HEAD on every invocation, including when the configuration cache is reused.

Schema-v3 mapping with either collector reads the effective fork settings immediately before test execution. It overrides
`maxParallelForks` to one with an explicit log message: reducing simultaneous workers preserves a
single JVM's output. It rejects `forkEvery > 0` because serial JVM replacement would still overwrite
that output and lose records. Finalization checks these settings again and rejects late changes
to either value, including changes made by another `doFirst` action. This is not a guard against
parallel tests inside one JVM.

When non-blank, `STP_MAPPING_COLLECTOR` must match the effective mapping collector; a mismatch fails
before tests. The environment value is read through Gradle providers for configuration-cache tracking.
Scope derivation and the production-sources file are prepared by the Test action after compilation;
configuration-time `getAllJvmArgs()` inspection neither scans classes nor writes the file.
Kotlin JVM main classes participate through the Java main source-set output, while Kotlin test
classes remain outside the production boundary. This does not add Kotlin Multiplatform support.

Every assigned schema-v3 ASM Test task validates its own output before aggregation. Its diagnostic
must decode as `agent-shell-1`, match the prepared revision, shard and fragment path, and report
positive `classesTransformed`. Zero-instrumentation failures include the effective includes,
excludes and production sources. The fragment must be complete, match the assignment binding and
belong exactly to that task's execution target, including setup-scope ownership.

Only `SKIPPED`, `FAILED` and `COLLECTION_FAILED` are accepted unmapped reasons. Unexpected identities
and duplicates reject mapping. For a completed, otherwise valid fragment, assigned identities absent
from both mapped and unmapped entries become `COLLECTION_FAILED`, using the same absorption policy as
Maven. The fragment is rewritten atomically with an `assignmentAbsorption` audit naming those tests,
the count, reason `ASSIGNED_TEST_NOT_REPORTED`, and `executionObserved=false`. Existing audits are
validated and merged; a warning names the Test task and newly absorbed identities. Absorption does
not repair incomplete or invalid output and does not invent execution evidence. These unmapped tests
are mandatory in selection while present at head, until a later map covers them again.

Rejections identify the Test task and violated rule. The previous aggregate is invalidated before
assigned ASM Test tasks execute, so a failed
finalization cannot leave an old accepted aggregate behind. Leftover fragments from tasks without
assigned tests are not inputs to aggregation. These rules do not change v2 or JaCoCo finalization.

Executable Jenkins mapping sets `stp.schemaVersion=3`, supplies an executable assignment and concrete
test-task scope, and uses the executable inventory/aggregation tasks above. Ordinary standalone plugin
usage remains on the logical schema-2 path unless those invocation inputs are supplied.

`ASM` is the production default and emits a schema-v2 fragment directly at
`build/stp/coverage/_generateSmartTestCoverage/<sanitized-shardId>/fragment.json`. The plugin resolves
the version-aligned `com.sap.oss.smart-test-picker:stp-agent` artifact through its internal resolvable
`stpAgent` configuration and supplies `-javaagent`; users do not locate the JAR or add JVM arguments.
In a source multi-project build this selects `:stp-agent`'s consumable shaded variant. Published usage
resolves the agent coordinate at exactly the Gradle plugin version. The publication contains the
runtime, JUnit adapter, and relocated ASM; consumers do not assemble those internals.
The default revision is `-Dstp.revision`, then `GIT_COMMIT`, then the explicit diagnostic value
`UNKNOWN`; CI should set `revision` or one of those inputs. `-Dstp.shardId` can override the normal
`gradle::generateSmartTestCoverage` identity.

Outside schema-v3 mapping, set `coverageCollector = 'JACOCO'` for the per-test exec/XML/legacy-map flow. There
is deliberately no `BOTH`, `AUTO`, or union mode. That legacy map uses legacy method strings;
the executable schema-v3 JaCoCo path preserves JVM method descriptors. Descriptor preservation
does not imply method-entry completeness: an implicit exception before a JaCoCo probe can leave
an entered method absent. The executable schema-v3 converter retains validated setup sessions as
task-owned `FRAMEWORK_SETUP` scopes; changes to their production classes select the affected
container's tests. Unsafe setup evidence rejects conversion. The legacy unversioned map cannot
represent this ownership and now rejects positive setup coverage rather than publishing pseudo-tests;
use executable schema 3 with an authoritative task assignment for such suites. Neither JaCoCo
path directly emits a schema-v2 fragment. See the [setup fix and selection proof](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/stp-gradle-setup-01/REPORT.md).
The legacy collector runtime and JaCoCo `test.exec` destination are configured only on the dedicated
mapping task, which then orders per-test exec conversion, XML generation, and legacy JSON generation.
ASM supplies class coverage, exact descriptor-aware method coverage, bounded supported setup scopes,
and direct schema-v2 fragments.

Known ASM limitation: Vintage tests reported with only a `ClassSource`, without a `MethodSource`,
cannot be attributed to a logical method. In schema-v3 mapping they remain unmapped as
`COLLECTION_FAILED` after assignment absorption, with an `unsupported-identity` diagnostic, even
when the test passed. Maven ASM has the same limitation. These identities remain mandatory in
selection while present at head.

On both schema-v3 collectors, disabled methods and unstarted tests under disabled or
assumption-aborted containers are positively recorded as `SKIPPED`, not absorbed. This includes
parameterized, repeated and factory MethodSource templates without generated children, including
those in nested classes. Tests that already ran retain their outcomes and coverage if a container
later aborts, for example in `@AfterAll`. Existing finalization guards still apply.

The [capability verification](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/stp-capabilities-01/REPORT.md) distinguishes
these output properties from attribution soundness and records probes for all four backends.

In the standalone schema-v2 path the collector attaches only to `generateSmartTestCoverage`, not
normal `test` or `smartTest`. Schema-v3 mapping attaches it to the assigned real Test tasks instead.
An independently applied project JaCoCo plugin may still attach its own agent to that mapping JVM;
this preserves the ordinary JaCoCo exec/report while ASM emits the STP fragment.

For schema-v3 mapping, ASM coexists with a project's JaCoCo setup: STP fragments are unchanged,
and the project's execution data and report counters remain intact. The JaCoCo collector instead
shares and resets the project's agent for each session. With attachment managed by the Gradle
`jacoco` extension, agent output is redirected to an STP-owned file; the project's configured
execution-data file stays absent or byte-identical.
Project `JacocoReport` and `JacocoCoverageVerification` tasks are skipped with an explanatory log
message during that mapping invocation. Run project coverage reports and checks separately.
Manually supplied literal `-javaagent` arguments are not parsed or rewritten; their destination
may receive partial data. Prefer extension-managed attachment or a separate coverage invocation.
JaCoCo conversion analyzes build-owned main class directories and JARs on the mapped Test task's
runtime classpath, including other Java projects, but not test outputs or third-party dependencies.

### generateSmartReports

Converts per-test `.exec` files (produced by the JUnit 5 extension in `smart-test-picker-core`) into JaCoCo XML reports. Each test method gets its own XML file.

Input: `build/jacoco/session_*.exec`
Output: `build/smart-reports/session_*.xml`

### generateTestCoverageJson

Parses the XML reports and builds a unified JSON coverage map. The map records which classes and methods each test covers, plus git metadata (commitId, baseBranch, timestamp).

Input: `build/smart-reports/*.xml`
Output: `build/test-coverage-map.json`

### selectTests

`selectTests` automatically depends on `generateHeadTestInventory`; users do not create the inventory
file. Discovery mirrors the standard `test` task's test class directories and runtime classpath.

Runs the 8-step selection flow:
1. Load coverage map
2. Validate metadata and commitId
3. Check commit distance
4. Check fullSuiteTriggers
5. Ensure `.gitattributes` has `*.java diff=java`
6. Detect changed classes and methods via `git diff`
7. Detect unmapped/new tests
8. Run dual-granularity matching

Input: `build/test-coverage-map.json`
Output: `build/selected-tests.json`

When any explicit revision is configured, all three are required. The generated inventory is stamped
with `prHeadRevision` only after workspace HEAD is verified, then the task delegates eligibility and
the committed `mapRevision..prHeadRevision` analysis to common core. `BASE_OUT_OF_DATE` skips
`smartTest`, `ERROR` fails visibly, `FULL_SUITE` leaves filtering unrestricted, `NONE` runs no tests,
and `SELECTED` preserves the existing mandatory class-widened filter. Without these inputs the existing
HEAD/worktree-aware local flow is unchanged.

### smartTest

Standard Gradle `Test` task with filters applied from `selected-tests.json`. Runs only impacted tests plus unmapped/new tests.

### generateTestReport

Produces a self-contained HTML report with stat cards, donut charts, coverage matrix, changed code listing, unmapped tests, and per-class source coverage pages.

Output: `build/reports/smart-test-picker/index.html`
