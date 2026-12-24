# smart-test-picker (Gradle Plugin)

Development examples use locally built `0.3.1-SNAPSHOT` artifacts; see
[local snapshot setup](../README.md#local-development-snapshots) before using these coordinates.

Gradle plugin for regression test selection. Registers tasks that automate the full pipeline: coverage map generation, test selection, filtered test execution, and HTML reporting.

Start with the [native v3 walkthrough](../docs/native-v3-walkthrough.md) for a runnable example,
including actual selected execution and ordinary builds before and afterwards.

## Native schema-v3 selection and execution

Coverage schema defaults to 3; no other value is supported. Set the frozen `integrationRevision`, `prBaseRevision`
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
checked again. Native selection includes all effective overloads of a selected method name in the
same exact binary class and Test target, since Gradle's method filters cannot distinguish signatures.
Each overload keeps its own parameter types and coverage. Unrelated methods and other targets are
not added; deleted or filtered overloads are not restored from the map. A manually supplied partial
overload assignment still fails before execution.
`classLevelSelection` does not broaden native executable selection.
`NONE` runs no tests; `FULL_SUITE` runs the scoped tasks with their original filters.
There is no synthetic mapping or logical execution fallback. The root coordinates selection even
when the plugin is also applied to subprojects; their selection coordinators are disabled.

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
    id 'com.sap.oss.smart-test-picker' version '0.3.1-SNAPSHOT'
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
    baseBranch = 'main'              // Legacy generation/remote storage, not the selection baseline
    maxCommitDistance = 500           // Max commits before map is considered stale (default: 500)
    classLevelSelection = false      // Independent legacy reporting only (default: false)
    fullSuiteTriggers = [            // Glob patterns that force full suite when matched
        'build.gradle',
        'gradle.properties',
        'src/main/resources/**'
    ]

    // Required selection inputs; all three must be frozen full commit IDs.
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
| `selectTests` | `SelectTestsTask` | Reads map + git diff, writes `build/selected-tests.json` |
| `smartTest` | lifecycle | Executes the selected original Test targets after validating the native decision |
| `generateTestReport` | `GenerateTestReportTask` | Produces HTML dashboard + source coverage pages |
| `generateSmartTestMapping` | lifecycle | Runs assigned original Test tasks and native aggregation |
| `generateGradleExecutableHeadTestInventory` | `GenerateGradleExecutableHeadTestInventoryTask` | Aggregates schema-3 identities owned by concrete Gradle test tasks |
| `generateGradleExecutableProjectInventory` | `GenerateGradleExecutableProjectInventoryTask` | Produces one project-local executable inventory part |
| `aggregateGradleExecutableCoverage` | `AggregateGradleExecutableCoverageTask` | Validates and joins target-owned schema-3 fragments for one assignment |

## Workflow

Use the [complete walkthrough](../docs/native-v3-walkthrough.md) for executable inventory,
assignment, mapping, joining and selection. Ordinary `help`, `test` and `build` do not require
an assignment and do not activate STP collection. Discovery is also assignment-free; invoke its
task directly. Mapping requires a revision-bound executable assignment.

The independent unversioned `generateSmartReports`, `generateTestCoverageJson` and reporting
tasks remain available for existing data. They are not stages of native v3 selection or publication.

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

ASM mapping requires at least one class to be instrumented in the
test JVM. A scope that instruments nothing fails with the agent's diagnostic and no accepted fragment.
This does not prohibit an individual test from having no coverage edges.

Schema-v3 mapping is a live observation, not a reusable build artifact. Project/head inventory,
assigned Test tasks, JaCoCo executable conversion and fragment aggregation always execute and never
restore outputs from the build cache. Their file/value inputs still declare build dependencies.
JaCoCo mapping sessions are cleared before each assigned Test execution. Ordinary builds without
v3 mapping retain normal test up-to-date/cache behavior. Inventory generation checks the actual
workspace HEAD on every invocation, including when the configuration cache is reused.

Multi-project mapping supports `--parallel --max-workers=2` (or more workers) with either collector,
including configuration-cache reuse. Each project resolves its own test selection and production
classpath; the root waits for every assignment check before any mapped Test task starts. Independent
Test tasks can then overlap. JaCoCo runtime dependencies are resolved by a root producer task and
passed through an ordered manifest classpath, preserving their original locations and directory
entries. JaCoCo fragment conversion runs in the Test task's owning project. These steps do not change
the original Test filters or the single-JVM policy for each mapped task.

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
assigned tests are not inputs to aggregation. JaCoCo retains its separate finalization rules.

Mapping supplies an executable assignment and concrete Test-task scope. ASM emits a schema-3
fragment at `build/stp/coverage/<sanitized-task-path>/<sanitized-shardId>/fragment.json`.
The plugin resolves the version-aligned `com.sap.oss.smart-test-picker:stp-agent` artifact through
`stpAgent`; users do not assemble the runtime or JUnit adapter themselves. In a source build
it uses the agent project's shaded variant. Set `revision` to the checked-out commit and optionally
set `shardId`; the default shard is `gradle:<Test task path>`. Targets always come from real tasks,
not from a manually configured execution target.

Explicit `coverageCollector = 'JACOCO'` uses the project's active agent and converts per-test sessions
directly into executable fragments. It preserves JVM descriptors and validated target-owned setup
scopes. An implicit exception before a JaCoCo probe can still leave an entered method absent.
Unsafe setup evidence rejects conversion. There is no `BOTH`, `AUTO` or union mode.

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

Collection attaches only during an explicit mapping invocation, to assigned original Test tasks.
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

`selectTests` generates a head-bound executable inventory from each concrete target's effective
selection. It loads the published map, validates all frozen revisions and completeness, and delegates
the committed diff and decision to the common selector. Missing or partial revision inputs fail;
staged, unstaged and untracked changes are outside this workflow.

Input: `build/test-coverage-map.json` (native gzip map).
Outputs: `build/selected-tests.json` and the explicit-result report. Errors invalidate the old decision.

### smartTest

Run separately after selection. The coordinator validates the decision and routes exact executable
identities to their original Test tasks. `BASE_OUT_OF_DATE` runs no tests, `ERROR` fails visibly,
`FULL_SUITE` preserves the scoped tasks' original filters, and `NONE` runs no tests. Missing,
malformed or foreign-target decisions cannot execute an earlier successful selection.

### generateTestReport

Produces a self-contained HTML report with stat cards, donut charts, coverage matrix, changed code listing, unmapped tests, and per-class source coverage pages.

Output: `build/reports/smart-test-picker/index.html`
