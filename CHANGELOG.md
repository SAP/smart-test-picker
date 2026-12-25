# Changelog

All notable changes to this project will be documented in this file.

## [Unreleased]

### Added

- Experimental, opt-in ASM queue occurrence context for issue #61 (`-Dstp.executor.queueOccurrence=true`,
  off by default). Stock `ThreadPoolExecutor` pools with array, linked, synchronous or scheduled queues,
  and the `Executors` delegates around them, receive the original task; the submitting owner travels with
  the queued submission. Other receivers keep call-site wrapping. The agent manifest now declares
  `Can-Retransform-Classes: true` for all users, also when the option is off.

### Fixed

- Gradle multi-project mapping supports project parallelism for ASM and JaCoCo without resolving
  another project's configurations outside their owning task, including configuration-cache reuse.
- The shaded ASM agent isolates Gson so applications using Gson 2.2.4 can publish coverage fragments
  without replacing their own Gson dependency or behavior.
- Native Maven and Gradle selection includes every effective overload of a selected method name
  within its exact class and execution target, so provider filters can execute the generated plan.
  Each signature keeps separate coverage; manually supplied partial overload assignments still fail.
- ASM preserves superclass dispatch for scheduled executor submissions, avoiding recursion in
  delegating overrides while retaining the submitting test's worker coverage for direct super calls.
- Native selection now includes successful tests with empty collected coverage for production-code
  changes, even when other tests have direct coverage matches. The rule applies to ASM and JaCoCo;
  empty diffs and test-only changes do not activate it.

## [0.3.0]

This section describes the local release candidate. Registry publication and the release tag are
separate steps; no publication date is claimed here.

### Added

- Native schema-v3 inventory, assignment, mapping, shard aggregation, CLI publication and selection
  for Maven and Gradle. Target-qualified identities keep namesake tests in different modules,
  provider executions and Gradle Test tasks separate.
- ASM collection by default on both build tools, with explicit JaCoCo support and cross-module
  production coverage. Both collectors account for skipped tests and unstarted methods under
  disabled or assumption-aborted containers without replacing outcomes of tests that already ran.
- Selection for nested production classes and complete nested test families, including setup
  coverage. New and unmapped head identities remain mandatory.
- A runnable Maven/Gradle walkthrough using local artifacts, real ASM fragments, packaged CLI join,
  selected execution, failure propagation and ordinary builds before and afterwards.
- Java 17 API/bytecode baseline, sources and Javadoc, publication metadata and shaded dependency
  notices. Publication coordinates cover the Gradle plugin and marker, Maven plugin, common, core,
  shaded agent and shaded CLI; runtime and JUnit adapter code remain bundled.

### Changed

- **Breaking:** coverage schema 3 is the only supported coverage format. Logical schema-2 models,
  codecs, selection APIs, inventory goals/tasks and synthetic mapping have been removed. Recollect
  coverage; relabeling old files does not migrate them.
- **Breaking:** native selection requires a published executable map, full frozen integration,
  PR-base and head revisions, and a matching executable head inventory. Local worktree selection,
  automatic map-cache fallback, CLI text/Ant selection output, `--prefer-map` and
  `--test-classes-dir` are removed.
- **Breaking:** Maven coordinates and the Gradle plugin ID use `com.sap.oss.smart-test-picker`;
  the Java package root is `com.sap.oss.smarttestpicker`. Consumers of the former
  `io.github.ljubisap` coordinates, plugin ID or package root must update their references.
- Maven now defaults to ASM. Set `smartTestPicker.coverageCollector=JACOCO` to retain the previous
  collector. ASM's single-JVM guard rejects unsupported fork configurations.
- Inventories respect the effective provider/Test task selection. Assignments may only narrow it;
  partial overloaded-method assignments are rejected rather than executing extra tests.
- Valid completed ASM fragments absorb unreported assigned identities as `COLLECTION_FAILED`
  with an audit; these identities remain mandatory while present at head. Invalid or incomplete
  collection is still rejected.
- Build-tool-managed JaCoCo attachment uses STP-owned output during mapping and project coverage
  consumers are skipped. Run project coverage separately; literal project-owned agent destinations
  are not isolated. Invocation-owned Maven agent directories are cleaned up.
- CLI join supports multiple targets of one build tool in either input mode, with shard-local test
  and setup ownership validation and verified atomic publication. Failed publication preserves the
  previous map; failed selection invalidates the previous decision.

### Fixed

- Unknown change impact, including unrepresented helpers, resources and build inputs, forces
  `FULL_SUITE` with an actionable reason instead of omitting potentially affected tests.
- Maven `smart-test` fails on `BASE_OUT_OF_DATE` without executing a previous selection.
- Gradle native selection and execution support strict configuration-cache reuse across consecutive
  PR revisions. Ordinary builds remain independent of mapping inputs and selection filters.
- ASM scope derivation follows reactor compilation, supporting cold Maven checkouts. Maven version
  detection uses `RuntimeInformation`.
- Maven JaCoCo fragments record positive non-execution as `SKIPPED`, consistently with execution
  evidence; any observed execution takes precedence.
- Version checks follow active coordinates and examples, work without Git metadata and permit a
  local staging override without changing documented source versions. Packaged Gradle plugin
  metadata tracks version changes; consumers resolve the matching agent version.

### Limits and migration

- Java 17 or later is required. Gradle supports 8.0 to below 10.0; Maven inventory/preparation require
  3.9 or later and are qualified on 3.9.15. Maven 4 is untested. See
  [compatibility](docs/compatibility.md) for qualified provider and Gradle versions.
- Maven preparation repeats early lifecycle phases. Provider classpath/test-directory customizations,
  unsupported parallel collection and shared cached web contexts remain limitations.
- ClassSource-only Vintage tests that JaCoCo maps are unmapped under ASM and remain mandatory
  while present at head.
- Independent unversioned generation, query, reporting and byte transport remain separate from the
  native workflow. Unversioned Gradle JaCoCo maps cannot represent setup ownership; use schema 3.
- Coverage schema 3 is independent of artifact version 0.3.0. Execution evidence stays at version 2;
  executable inventories, assignments and execution plans retain version 1.
