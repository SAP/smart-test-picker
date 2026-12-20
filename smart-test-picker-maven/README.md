# smart-test-picker-maven

Maven plugin providing mojo implementations for the coverage pipeline.

## Native schema-v3 selection and execution

With a published schema-v3 map, `root-select-tests`, `select-tests` and `smart-test`
use executable inventories and the common selector. `selectedExecutableTests` is the
authoritative result; `selectedTests` is only its logical compatibility view. Identical
test names in different modules or provider executions are not interchangeable.

Compile the reactor and supply the frozen revisions, for example:

```bash
mvn test-compile smart-test-picker:root-select-tests test \
  -DsmartTestPicker.integrationRevision="$INTEGRATION_SHA" \
  -DsmartTestPicker.prBaseRevision="$BASE_SHA" \
  -DsmartTestPicker.prHeadRevision="$HEAD_SHA"
```

The root map is `target/test-coverage-map.json`. Selection discovers each configured
Surefire/Failsafe execution using its effective filters. The default Surefire execution
uses the unqualified module target; additional executions use provider/execution qualifiers.
For maps collected with explicit qualifiers, supply the same
`smartTestPicker.executionType`, `smartTestPicker.executionId` and optional
`smartTestPicker.executionProfile` properties. `smartTestPicker.testFilter` remains an
additional narrowing filter. A qualifier is never reconstructed from a logical test name.
Provider-specific method filters are pinned separately in each module and execution.
Unselected executions run no tests. The build's tags, engines and exclusions still apply;
partial overloaded-method selections are rejected rather than widened.
`classLevelSelection` remains a legacy option; it never broadens a native executable decision.

Use `smart-test-picker:smart-test` instead of `root-select-tests test` to execute the
selected targets through an in-process `verify` lifecycle. This v3 path does not recollect
or merge the baseline through legacy map codecs. Early lifecycle phases can repeat;
do not bind `smart-test` into the lifecycle it invokes. `NONE` executes no tests and
`FULL_SUITE` retains the build's normal test selection. Schema-v2 workflows are unchanged.
Schema-v3 selection requires the explicit frozen revisions; it never falls back to the
logical workspace-selection path when those inputs are omitted.

Native schema-v3 selection treats a changed Java test source as a whole test family: direct
methods, Jupiter `@Nested` children, siblings and deeper descendants, even when the outer class
has no direct test. An outer fixture can affect every descendant, so this is file-level rather
than changed-method selection. Binary names and parameter signatures stay intact. Shared sources
select all runnable module/provider occurrences without inferring unique ownership from the path.
Production-only changes retain target-specific coverage. Maps with correct nested identities
need no migration or recollection.

## Collector isolation

Core's SPI components are inactive unless the test JVM receives
`smartTestPicker.collectionEnabled=true`. Plain `mvn test` with consumer-declared
core works without any agent, with extension autodetection on or off. Inactive
components ignore even an invalid `smartTestPicker.coverageCollector` value.

For active collection, `smartTestPicker.coverageCollector=ASM|JACOCO` selects the
collector; absent/blank selection defaults to ASM for schema-v3 mapping. Schema-v3 mapping preparation
sets activation and selection in Surefire/Failsafe. Legacy/manual mapping profiles
must explicitly enable collection; an output directory alone does not activate it.
Maven schema-v1/v2 flows support only JaCoCo and retain it as their default.
For schema-v3 JaCoCo mapping, select `-DsmartTestPicker.coverageCollector=JACOCO`;
`-DsmartTestPicker.coverageCollector=ASM` remains an explicit equivalent of the default.
Package prefixes are derived from compiled production outputs unless explicitly overridden.
Preparation supplies activation and attaches the agent automatically after fork
validation. Core remains silent in active ASM mode.

Managed Maven bootstrap propagates the selected value (user property, then project
property, then JVM property) and injects core only for JaCoCo. Automatic ASM
attachment belongs exclusively to mapping preparation, not managed selection.
ASM fragment finalization and reactor aggregation use the evidence contract below.
Managed selected execution also explicitly activates its core evidence collection and retains
its JaCoCo default; it is not a mapping invocation. Manually activated core collection likewise
retains its own JaCoCo default.
Active JaCoCo without its runtime still fails closed with the existing error
message. See [the activation correction and validation](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-03-fix/REPORT.md).

### ASM mapping fork restriction

When ASM is selected, `prepare-reactor-executable-mapping` rejects unsafe fork
settings before test execution. Single-output ASM mapping requires `forkCount=1`
and `reuseForks=true`. Concurrent forks and successive non-reused forks overwrite
the same fragment; `forkCount=0` does not start the required agent fork.
CPU-relative counts, unresolved expressions, and legacy `forkMode` are rejected
conservatively. JaCoCo preparation is unchanged.

The check uses the effective reactor model (including inherited configuration,
plugin management and active profiles), execution-level configuration and Maven's
parameter expression evaluator for user, project and JVM properties. Validated
settings are frozen as literal values for the subsequent provider execution.
All configurations of the chosen provider in assigned modules are checked, even
if a particular execution will not run. Run preparation before the test lifecycle.
Attaching the agent manually without this goal bypasses the guard and is not the
supported prepared path. Per-fork merging remains deferred. See the
[fork guard evidence and limitations](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-04/REPORT.md).

### Prepared ASM attachment

With an existing schema-v3 shard assignment and matching revision/shard inputs:

```sh
mvn com.sap.oss.smart-test-picker:smart-test-picker-maven:0.3.0-SNAPSHOT:prepare-reactor-executable-mapping \
  test -DsmartTestPicker.testsFile="$ASSIGNMENT" \
  -DsmartTestPicker.revision="$REVISION" -DsmartTestPicker.shardId="$SHARD" \
  -DsmartTestPicker.coverageCollector=ASM
```

Do not add a manual STP `-javaagent` argument. With no includes property, preparation
compiles the active reactor and then derives package prefixes from its production classes.
An empty assignment does not require compilation or derived scope. Maven's collected
project model also identifies reactor dependencies omitted by `-pl`: their installed
main JARs supply packages and allowed code sources. Install the exact head first;
third-party dependencies and test JARs are not scanned. No scope is inferred from
groupId. Default-package classes cannot be represented and fail preparation.

An explicit nonblank `smartTestPicker.asm.includes` overrides derived prefixes;
blank/malformed overrides fail. Optional
`smartTestPicker.asm.excludes` accepts the same comma-separated package-prefix
syntax. Prefixes may use dots or slashes and are normalized to trailing dots.
Both paths enforce an exact production code-source allowlist, excluding custom
test outputs, test JARs and third-party classes even when they share packages.
The installed artifacts must correspond to the prepared head; this is not artifact
provenance verification. A module omitted from Maven's collected model cannot be
identified as reactor-owned. See [scope evidence and boundaries](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-08/REPORT.md).

Zero instrumented classes across a mapping fork fails closed with the effective
scope/count; no fragment/evidence is accepted. An individual test with no edges
remains valid when the fork did instrument production classes. This also means a
fork with only disabled tests, or no production classes loaded at all, fails this
guard rather than publishing an unverified empty map.

Preparation resolves `com.sap.oss.smart-test-picker:stp-agent:jar:<plugin-version>`
through the current Maven repository session and **project dependency repositories**.
Publish the shaded `stp-agent` artifact at the same version as the Maven plugin;
declaring it as a plugin or test dependency is unnecessary. Missing version metadata
or an unresolvable artifact fails preparation. The agent JAR supplies its bundled
runtime and JUnit adapter without adding them to the Maven plugin realm.

Existing provider `argLine` content stays first and STP is appended last. Use
`@{argLine}` to retain JaCoCo `prepare-agent` late expansion with literal options,
for example `@{argLine} -Xmx2g -Dproject.option=value`. An absent `argLine` uses
that late-expansion property automatically; `${argLine}` is preserved as late
expansion as well. The proven combined order is JaCoCo, project options, STP.
No reversed-agent-order claim is made. Quoted STP arguments support paths with
spaces; values containing agent-protocol delimiters or unresolved placeholders
fail preparation.

Each assigned target gets its own canonical target, revision, shard, deterministic
run ID, fragment output and diagnostic output. Unassigned modules receive no agent.
The fragment uses `smartTestPicker.moduleFragmentOutput`; diagnostics use
`smartTestPicker.moduleDiagnosticOutput`. `smartTestPicker.moduleEvidenceOutput`
is reserved for real execution evidence v2, written by `generate-coverage-fragment`.
See [attachment validation](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-05/REPORT.md) for the earlier
attachment-only stage and [the current evidence decision](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-06/DECISION.md).
The [Maven ASM fragment/evidence validation](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-06/REPORT.md)
records real Surefire/Failsafe outcomes and aggregation checks.

### Project JaCoCo report coexistence

The prepared ASM path preserves the project's JaCoCo XML counters in the tested
Maven/Surefire configuration, with both a literal JaCoCo agent argLine and
`prepare-agent` plus `@{argLine}`. The permanent regression compares every class
and method counter, including enum/record/bridge filters and an implicit exception,
and checks the actual fork command for JaCoCo-before-STP ordering. Core can remain
on the test classpath: the measured ASM runs make no reset/dump/snapshot calls
against the project's JaCoCo runtime.

Keep the project JaCoCo agent before STP; do not manually reverse the order.
ASM-first causes execution-data/class mismatches in the ordinary report and changes
generated-code filtering when analyzing the transformed bytes. This bounded Maven
proof does not establish arbitrary agent order/JVM compatibility. Current Gradle
coexistence also has permanent report-preservation regressions; see its module README.
See [versions, exact counters and inverse-order evidence](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/maven-asm-07/REPORT.md).

### ASM fragment finalization and aggregation

Keep the existing mapping profile's `generate-coverage-fragment` binding at
`verify`. `generate-reports`, if bound, skips JaCoCo XML conversion in ASM mode.
With that project configuration (as in the `schema-v3-reactor` fixture), the full
Maven collection command is:

```sh
mvn com.sap.oss.smart-test-picker:smart-test-picker-maven:0.3.0-SNAPSHOT:prepare-reactor-executable-mapping \
  verify com.sap.oss.smart-test-picker:smart-test-picker-maven:0.3.0-SNAPSHOT:aggregate-reactor-coverage-fragment \
  -DsmartTestPicker.schemaVersion=3 -DsmartTestPicker.coverageCollector=ASM \
  -DsmartTestPicker.testsFile="$ASSIGNMENT" \
  -DsmartTestPicker.revision="$REVISION" -DsmartTestPicker.shardId="$SHARD" \
  -DsmartTestPicker.fragmentOutput="$SHARD_FRAGMENT" -DsmartTestPicker.evidenceOutput="$SHARD_EVIDENCE"
```

Preparation sets per-module paths under the configured build directory's `stp/`:

| Artifact | Filename | Writer |
| --- | --- | --- |
| Schema-v3 fragment | `coverage-fragment-v3<suffix>.json` | ASM agent |
| Diagnostic (`agent-shell-1`) | `asm-agent-diagnostic<suffix>.json` | ASM agent |
| Execution evidence v2 | `execution-evidence-v2<suffix>.json` | Maven fragment goal |

Unqualified targets have no suffix. Qualified targets retain the preparation
suffix, for example `-module-b_failsafe_fixture-it`. Aggregation resolves all
assigned targets against the active reactor and reads their exact qualified files;
it does not scan for a latest file. Collect each provider with its matching
assignment and `executionType`/`executionId`, then aggregate their union assignment.
Preparation clears only the current target's prior outputs, preserving other
provider results. No per-fork merge is supported.

Finalization validates the agent fragment and derives positive evidence:
mapped and FAILED identities are EXECUTED; SKIPPED (disabled or aborted-only)
identities are NON_EXECUTED. FAILED retains no partial coverage and dominates an
aborted invocation of the same logical test. SKIPPED remains in the fragment;
it is not an executed coverage owner. Missing observations are never inferred as
non-execution. Binding, exact assignment partition, duplicates and collection
completeness are validated before the final pair is accepted.

Maven test failures still fail the build. STP does not enable test-failure-ignore;
inspection of failed-test evidence must preserve the original test result. The
agent fragment is rewritten atomically only when assignment absorption adds or merges its audit.
Absorbed identities are coverage owners in evidence, not proof of physical execution; consult
`assignmentAbsorption.executionObserved=false`. Missing or unsafe inputs leave
no successful evidence output. This does not add
per-fork merging or ClassSource-only Vintage support.

Known ASM limitation: a Vintage runner can report a test with only a `ClassSource`, without a
`MethodSource` identifying its Java method. Such a test may execute successfully but remains
unmapped as `COLLECTION_FAILED` after assignment absorption, with an `unsupported-identity`
diagnostic. The same limitation applies to Gradle ASM. Assigned identities still present at head
remain mandatory in selection.

On both ASM and JaCoCo schema-v3 paths, disabled methods and unstarted tests under disabled or
assumption-aborted containers are positively recorded as `SKIPPED`, including parameterized,
repeated and factory MethodSource templates without generated children and tests in nested classes.
They belong to `NON_EXECUTED`, not `EXECUTED` or coverage owners, and are not absorbed.
A later container abort does not reclassify tests that already ran. For JaCoCo, any execution
identity sidecar wins over non-execution markers: PASS stays mapped and FAIL stays `FAILED`.
Only assigned non-executed identities are added to schema-v3 fragments; schema-v1/v2 output
and Maven evidence classification are unchanged. Existing finalization guards still apply.

## Coordinates

```xml
<plugin>
    <groupId>com.sap.oss.smart-test-picker</groupId>
    <artifactId>smart-test-picker-maven</artifactId>
    <version>0.3.0-SNAPSHOT</version>
</plugin>
```

## Goals

| Goal | Mojo Class | Description |
|------|-----------|-------------|
| `generate-coverage-map` | `GenerateCoverageMapMojo` | Generates JSON coverage map from per-test XML reports |
| `generate-coverage-fragment` | `GenerateCoverageFragmentMojo` | Generates JaCoCo schema-v2/v3 fragments or finalizes ASM schema-v3 fragments with assignment absorption and execution evidence |
| `generate-head-test-inventory` | `GenerateHeadTestInventoryMojo` | Discovers exact JUnit identities for the current module without running tests |
| `generate-reactor-head-test-inventory` | `GenerateReactorHeadTestInventoryMojo` | Writes one authoritative inventory for the effective reactor |
| `prepare-reactor-executable-mapping` | `PrepareReactorExecutableMappingMojo` | Routes a schema-3 executable assignment to exact reactor targets before test execution |
| `aggregate-reactor-coverage-fragment` | `AggregateReactorCoverageFragmentMojo` | Validates and atomically publishes the reactor fragment/evidence pair |
| `merge-executable-head-test-inventories` | `MergeExecutableHeadTestInventoriesMojo` | Merges target-qualified inventory parts |
| `merge-executable-target-fragments` | `MergeExecutableTargetFragmentsMojo` | Merges target-owned executable fragments |
| `select-tests` | `SelectTestsMojo` | Runs test selection and writes `selected-tests.json` |
| `generate-report` | `GenerateReportMojo` | Generates HTML dashboard report |
| `generate-reports` | `GenerateReportsMojo` | Converts `.exec` files to XML reports |
| `merge-coverage-maps` | `MergeCoverageMapsMojo` | Merges coverage maps from multi-module builds |
| `merge-test-metrics` | `MergeTestMetricsMojo` | Merges per-test metrics from multi-module builds |

## Multi-Module Support

For executable schema 3, use the reactor inventory goal with `-DsmartTestPicker.schemaVersion=3`.
It records canonical Maven execution targets rather than inferring module ownership from package or
class names. Jenkins executable mapping supplies an assignment, invokes
`prepare-reactor-executable-mapping`, executes the ordinary configured test lifecycle, and invokes
`aggregate-reactor-coverage-fragment`. Logical schema-2 goals remain supported for their existing
contract; they are not a substitute for target-qualified ownership.

### Executable inventory and provider selection

Schema-v3 inventories follow the selected Surefire or Failsafe execution, not every test found on
the module classpath. Maven merges plugin and execution configuration, active profiles and property
expressions. STP uses the resolved provider's own pattern implementation and JUnit Platform filters
for includes/excludes and their defaults, includes/excludes files, POM `test`, groups/excludedGroups
(including tag expressions), and included/excluded JUnit engines. Ant paths, simple names, regex,
negation and method patterns retain provider semantics. `smartTestPicker.testFilter` is an additional
narrowing filter. Provider differentials cover Surefire and Failsafe 3.2.5, 3.5.6 and 3.6.1.

This changes earlier inventories: Surefire no longer inventories tests it would not run, Failsafe
follows its own selection, and assignments accepted before this validation may now be rejected.
Preparation compiles reactor test classes before validating all assigned targets, before any test
execution or assignment-filter installation. Fork guards, the collector manifest check and explicit
ASM include validation run before compilation; compiled-class scope derivation runs afterwards.
Identical production/test output directories and default-package production classes are rejected
before tests run. Zero instrumented classes is rejected at finalization from the agent diagnostic,
after tests ran, and leaves no accepted aggregate.
An identity outside the effective selection rejects preparation with its target and identity.
After validation, preparation pins exact method-name filters, so a literal project `includes`,
`test` or `includesFile` cannot add unassigned tests. Original exclusion decisions participate in
preflight; tags and engine filters also remain active in the provider run. Unselected provider
executions are suppressed. Missing-result absorption at finalization is unchanged.

Preparation runs the active reactor's lifecycle through `test-compile`, not just the compiler goal.
If the same invocation then requests `test` or `verify`, plugin executions bound through
`test-compile` run again. This includes resource processing, generators, validators and other
early-phase work; plugins with side effects must tolerate that repetition. Tests themselves still
run once. A direct provider goal after preparation does not repeat the lifecycle on its own.

Preparation uses Maven core lifecycle internals and is qualified on Maven 3.9.15. Maven 4 is untested.
Schema-v3 inventory generation and mapping preparation reject Maven versions below 3.9 with a
diagnostic naming the running version and the requirement. Other plugin entry points are unchanged.

Provider method filters cannot distinguish parameter types. Assign all effective overloads of a
class/method together; a partial overload assignment is rejected with assigned and missing identities.
The standard sharder already assigns whole classes.

Only the JUnit Platform provider is supported for this path. Unsupported configurations, including
`dependenciesToScan`, `suiteXmlFiles`, legacy Surefire provider dependencies and command-line `-Dtest`
or `-Dit.test`, fail with module/provider/execution context rather than writing a partial inventory.
Discovery requires a JUnit Platform engine on the project's resolved test runtime classpath;
provider-only engine injection is not supported. An omitted launcher is resolved at the project's
Platform engine version.
Configure selection in the build instead. Schema-v2 inventory behavior is unchanged.
Review probes of provider defaults also matched ordinary execution on Surefire/Failsafe 3.0.0 and
3.1.2; these narrow probes do not extend the fully qualified version matrix. Version 2.22.2 is
rejected because its discovery API is incompatible. Compatibility failures identify the module,
provider, execution, resolved version and qualified versions; they never fall back to unfiltered
discovery.

Use the aggregator inventory goal after test compilation to write exactly one inventory under the
Maven execution root (by default, `.stp/head-test-inventory.json`):

```bash
mvn process-test-classes com.sap.oss.smart-test-picker:smart-test-picker-maven:0.3.0-SNAPSHOT:generate-reactor-head-test-inventory \
  -DsmartTestPicker.schemaVersion=3 \
  -DsmartTestPicker.prHeadRevision="$GIT_COMMIT"
```

`generate-head-test-inventory` remains a single-module goal. The reactor goal uses the effective
`${reactorProjects}` list, so Maven `-pl ... -am` limits the inventory to that effective reactor.

Selector goals generate inventory automatically. Root and `smart-test` flows discover every non-POM
reactor module using its test output and test runtime classpath; an exact cross-module identity
collision fails open.

### Legacy map aggregation

For the legacy map flow, each module generates its own coverage map. The
`merge-coverage-maps` goal combines them; it is not the schema-v3 fragment joiner.

The merge is typically bound to the last module in the reactor using the `isLastModule()` pattern:

```xml
<plugin>
    <groupId>com.sap.oss.smart-test-picker</groupId>
    <artifactId>smart-test-picker-maven</artifactId>
    <version>0.3.0-SNAPSHOT</version>
    <executions>
        <execution>
            <id>generate-map</id>
            <goals>
                <goal>generate-coverage-map</goal>
            </goals>
        </execution>
        <execution>
            <id>merge-maps</id>
            <goals>
                <goal>merge-coverage-maps</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

## Test Filtering

`SmartTestFilter` integrates with Maven Surefire/Failsafe to filter tests based on the `selected-tests.json` output. It reads the selection result and includes only the selected and unmapped tests.

## Configuration

Common parameters across mojos:

| Parameter | Default | Description |
|-----------|---------|-------------|
| `baseBranch` | `main` | Git branch used as diff baseline |
| `maxCommitDistance` | `500` | Maximum commits before map is stale |
| `coverageMapFile` | `${project.build.directory}/test-coverage-map.json` | Coverage map path |
| `selectedTestsFile` | `${project.build.directory}/selected-tests.json` | Selection output path |

The `select-tests`, `root-select-tests`, and `smart-test` goals also support additive explicit PR mode
through `smartTestPicker.integrationRevision`, `smartTestPicker.prBaseRevision`, and
`smartTestPicker.prHeadRevision`; setting any one requires all three frozen full commit IDs. Inventory
generation uses the target test runtime (`ResolutionScope.TEST`) and stamps `prHeadRevision` only after
workspace HEAD verification. The goals delegate revision policy and committed
`mapRevision..prHeadRevision` analysis to common core. `BASE_OUT_OF_DATE` prevents selective execution,
`ERROR` fails the goal, and normal `FULL_SUITE`, `NONE`, and `SELECTED` retain their established
Surefire/filter behavior. With no explicit revisions the local/worktree flow is unchanged.

## Per-Test Coverage Collection (JaCoCo)

In prepared schema-v3 mapping, ASM coexists with the project's JaCoCo setup and leaves its
execution data and report counters intact. The JaCoCo collector shares and resets that agent:
For attachment managed by `jacoco-maven-plugin`, STP redirects `prepare-agent` and
`prepare-agent-integration` output to a private STP file, leaving the project's configured
execution-data file absent or byte-identical regardless of append.
The invocation-owned agent file and its directory are removed when the Maven session ends;
per-test session files remain available to STP conversion and finalization.
Project JaCoCo `report`, `report-integration`, `report-aggregate`, `check`, `merge` and `dump`
executions are skipped with a message naming the execution. Agent attachment remains active;
run project reports and checks in a separate invocation. Bound offline `instrument` executions
are unsupported and rejected before compilation or tests. Conversion uses the same production
source boundary as ASM, including installed JARs of omitted reactor dependencies. Preparation
invalidates the requested aggregate and evidence before tests, so a failed test cannot leave a
previously accepted aggregate behind.

STP does not parse or rewrite a literal JaCoCo `-javaagent` in a project's own `argLine`.
That agent remains the active collector, but its destination may receive partial data during
mapping because of per-test resets. Project JaCoCo consumers are still skipped. Prefer
plugin-managed attachment, or run project coverage in a separate invocation.

Collection reuses the JaCoCo agent active inside the Surefire/Failsafe fork. Per-test execution
data is obtained from the runtime API and written to `session_*.exec` under `stp.exec.dir`.
Literal `argLine` attachment and JaCoCo `prepare-agent` (including `@{argLine}` late evaluation)
share the same single-agent capture path. If no active runtime is
visible in the test fork, mapping fails immediately with a focused diagnostic. Reset/snapshot is
sequential and does not add support for parallel per-test mapping.

The supported runtime API exposes one active agent but does not enumerate agents. STP never attaches
a second agent; JVMs independently configured with multiple JaCoCo agents remain unsupported and
cannot be diagnosed more precisely through that API.

The Maven plugin requires `smart-test-picker-core` as a test dependency for per-test coverage. On projects using JUnit Platform 6.x or Surefire 3.x, enable Jupiter extension auto-detection in surefire:

```xml
<dependencies>
    <dependency>
        <groupId>com.sap.oss.smart-test-picker</groupId>
        <artifactId>smart-test-picker-core</artifactId>
        <version>0.3.0-SNAPSHOT</version>
        <scope>test</scope>
    </dependency>
</dependencies>

<build>
    <plugins>
        <plugin>
            <artifactId>maven-surefire-plugin</artifactId>
            <configuration>
                <properties>
                    <configurationParameters>
                        junit.jupiter.extensions.autodetection.enabled = true
                    </configurationParameters>
                </properties>
            </configuration>
        </plugin>
    </plugins>
</build>
```

## Managed selected-test execution

The packaged Jenkins Maven adapter registers `StpMavenLifecycleParticipant`. It is inactive unless
the invocation-scoped `stp.maven.execution.management=true` property is supplied by
`smartTestPicker(manageMavenExecution: true)`. In managed mode it:

1. decodes and validates the common execution-plan contract;
2. resolves canonical Maven targets against `MavenSession.getAllProjects()`;
3. rejects unresolved targets and conflicting caller reactor selectors;
4. restricts `SELECT` to the distinct owning modules before their lifecycles run;
5. installs target-qualified Surefire/Failsafe method filters; and
6. validates invocation-scoped identity sidecars against the exact plan.

`RUN_ALL` leaves the reactor unrestricted, while an empty `SELECT` is handled by Jenkins as an
explicit managed-body skip. The participant never adds `-am`. A preceding exact-head install must
provide dependencies required by narrowed modules. Final evidence is written even after a normal
Maven failure when the session callback is reached; it cannot make the failed Maven invocation
successful.

## Schema-v2 fragment production and reactor aggregation

The additive `generate-coverage-fragment` goal consumes the identity sidecars emitted by
`smart-test-picker-core` and the status/XML artifacts emitted by `generate-reports`. CI must supply
the exact revision and shard; the plugin never discovers Git revision for this goal.

```bash
mvn verify \
  com.sap.oss.smart-test-picker:smart-test-picker-maven:aggregate-reactor-coverage-fragment \
  -DsmartTestPicker.revision="$GIT_COMMIT" \
  -DsmartTestPicker.shardId="maven-1" \
  -DsmartTestPicker.fragmentOutput=target/coverage-fragment-v2.json \
  -DsmartTestPicker.evidenceOutput=target/execution-evidence-v1.json
```

By default, `generate-coverage-fragment` preserves the single-module contract and writes the paths
selected by `smartTestPicker.fragmentOutput` and `smartTestPicker.evidenceOutput` (defaulting to
`target/coverage-fragment-v2.json` and `target/execution-evidence-v1.json`). A reactor build opts in
to module-local intermediates with `smartTestPicker.moduleFragmentOutput` and
`smartTestPicker.moduleEvidenceOutput`; both must be configured together and conventionally point
to `target/stp/coverage-fragment-v2.json` and `target/stp/execution-evidence-v1.json`. The public,
`aggregator=true` `aggregate-reactor-coverage-fragment` goal consumes only those conventional files
after the reactor's `verify` lifecycle and atomically publishes the final paths supplied by Jenkins.
Invoke it after `verify` in the same Maven command; a root project's `verify` runs before child
modules reach that phase.

The aggregator uses `STP_MAPPING_TESTS_FILE` as its authoritative shard assignment
(`smartTestPicker.testsFile` is available for focused invocations). It rejects missing assigned
module outputs, binding mismatches, global identity duplication, evidence overlap, and identities
outside the shard. Non-POM modules with no assigned JUnit tests and no sidecars do not participate.
There are no defaults for revision
or shard. Maven preserves JVM method descriptors from JaCoCo XML and converts positive
`setup:<className>` sessions into `FRAMEWORK_SETUP` scopes owned by that test container.
Descriptor preservation does not guarantee method-entry completeness or temporal attribution
soundness. See the [capability verification](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/stp-capabilities-01/REPORT.md).
A missing identity, exec, status, XML,
or a malformed artifact makes the local fragment incomplete. This is collector-local truth only;
expected-test and expected-shard completeness remain orchestration concerns.
