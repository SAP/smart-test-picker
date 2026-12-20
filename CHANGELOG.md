# Changelog

All notable changes to this project will be documented in this file.

## [Unreleased]

### Added
- Local Central-compatible publications with real source/Javadoc artifacts, third-party notices,
  signed bundle verification and a Java 17 API baseline. No registry publication is implied.
- Source-checked configuration reference and schema-v3-first setup documentation; historical
  design and validation records now live under `docs/history/`.
- Executable coverage-map schema 3 with target-qualified identities, inventories, assignments, fragments and maps.
- Gradle ASM mapping with target-aware routing and retained JaCoCo fallback.
- Maven reactor inventory, executable mapping aggregation, target resolution and managed selected-test evidence verification.
- Central failure policy and revision-bound explicit/automatic selection contracts used by the Jenkins integration.

### Changed
- CLI `join-fragments` accepts multiple execution targets of one build tool in both input modes.
  Multi-target summaries use sorted `executionTargets`; single-target summaries are unchanged.
- Maven schema-v3 mapping now defaults to ASM, like Gradle; set
  `smartTestPicker.coverageCollector=JACOCO` to keep the previous collector.
- The Maven default now enforces the ASM fork guard: unsupported configurations such as
  `forkCount=2` fail instead of using the JaCoCo path.
- ClassSource-only Vintage tests, which JaCoCo maps, become unmapped under the Maven ASM default
  and are always selected while present at head. Gradle ASM has the same limitation.
- Maven JaCoCo schema-v3 fragments now include positively non-executed assigned tests as unmapped
  `SKIPPED`, matching the other collector/tool combinations. Schema-v1/v2 output is unchanged.
- Maven derives the ASM scope after reactor compilation, allowing mapping from a cold checkout.
- Maven and Gradle schema-v3 inventories follow effective provider/Test task selection. Assignments
  may only narrow it; partial overload assignments are rejected before test execution.
- Completed valid ASM target fragments on both tools absorb unreported assigned tests as
  `COLLECTION_FAILED`, with an audit. These tests remain mandatory while present at head.
- JaCoCo mapping retains cross-module coverage, isolates build-tool-managed agent output, and skips
  project coverage consumers. Literal project agent destinations remain outside isolation.
- Gradle inventory supports 8.0 to below 10.0. Maven schema-v3 inventory/preparation require 3.9 or
  later, qualified on 3.9.15; Maven 4 remains untested. Preparation repeats early lifecycle phases.
- Unified all STP-owned module versions on `0.3.0-SNAPSHOT`.
- Coverage-map schema 2 remains the logical wire family; schema 3 is the executable target-aware family. These schema numbers are independent from artifact versions.
- Test identity, map and execution contracts now fail closed on incompatible or incomplete evidence.
- BREAKING: Maven groupId migrated from `io.github.ljubisap` to `com.sap.oss.smart-test-picker`
- BREAKING: Gradle plugin ID migrated from `io.github.ljubisap.smart-test-picker` to `com.sap.oss.smart-test-picker`
- BREAKING: Java package root migrated from `io.github.ljubisap.smarttestpicker` to `com.sap.oss.smarttestpicker`. Consumers extending public APIs must update their imports.

### Fixed
- Native schema-v3 selection includes all current tests in a changed Java test source's outer and
  nested binary classes, even when the outer class has no direct tests. File-level selection keeps
  method signatures and each runnable execution target; maps with correct nested identities need
  no recollection.
- Native Gradle selection and execution support strict configuration-cache storage and reuse,
  track replacement map/inventory inputs, and revalidate selection at consecutive PR revisions.
- CLI publication verifies every reported identity and setup owner against its own shard assignment,
  preserving distinct coverage for equal logical tests in different execution targets.
- Schema-v3 PR selection preserves execution targets, avoiding unrelated namesake tests and
  selecting new target occurrences even when their logical test already exists in the map.
- Schema-v2/v3 selection includes tests covering nested production classes when the enclosing
  Java source changes, for both direct and setup coverage, without recollecting existing maps.
- The shared JUnit adapter records unstarted method templates under disabled or aborted containers
  as `SKIPPED` on Maven and Gradle ASM, as well as directly disabled parameterized methods.
- JaCoCo accounts for unstarted tests and method templates under skipped or aborted containers on
  both tools; a later container abort preserves already observed outcomes and coverage.
- Maven JaCoCo schema-v3 skipped entries agree with non-execution evidence: any execution sidecar
  takes precedence, preserving mapped PASS and unmapped FAILED outcomes.
- Maven version detection uses injected RuntimeInformation rather than the maven-core manifest.
- Invocation-owned Maven JaCoCo agent directories are cleaned when the session finishes, without
  changing the project's execution-data file.
- JUnit Vintage `ClassSource` executions and implicit Surefire providers now produce canonical, invocation-bound execution evidence.
- Gradle JaCoCo executable mapping preserves collected container setup coverage as target-owned `FRAMEWORK_SETUP` scopes, so setup-only changes select the affected container's tests. Invalid setup evidence rejects fragment generation.

### Migration notes
- The legacy unversioned Gradle JaCoCo map cannot represent setup ownership and now rejects positive setup coverage instead of publishing it under a pseudo-test. Use executable schema 3 with an authoritative task assignment; see [STP-GRADLE-SETUP-01](https://github.com/SAP/smart-test-picker/blob/2cf74c0466049cbf80fe1bf38ed794e113f9fbef/verification/stp-gradle-setup-01/REPORT.md).
- Schema 2 maps cannot be treated as schema 3 executable maps; regenerate or retain the matching reader/workflow rather than changing the declared schema version.
- Consumers of the previous Maven coordinates, Gradle plugin ID, or Java package root must update to the `com.sap.oss.smart-test-picker` / `com.sap.oss.smarttestpicker` namespaces.
