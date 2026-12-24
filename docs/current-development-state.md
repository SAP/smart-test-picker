# Current development state

The current development version is `0.3.1-SNAPSHOT`; artifact and wire-format versions are independent.
Build this snapshot locally as described in the [walkthrough](native-v3-walkthrough.md); it is not fetched from Maven Central or the Gradle Plugin Portal.
Use the [root workflow](../README.md), [configuration reference](configuration-reference.md) and
[compatibility table](compatibility.md) for setup, not historical task reports.

## Mapping and selection

Gradle and Maven support executable schema-v3 inventory, target assignments, collection and shard
aggregation. Inventory follows the build's effective JUnit Platform selection. Mapping checks that
assignments only narrow that selection and rejects a partial set of overloads sharing a method name.
The CLI joins complete shards for one or more execution targets of the same build tool and loads
the published map for explicit PR selection. Ownership is checked against each reporting shard's
assignment, including setup scopes. It does not discover tests or produce shard plans.
CLI, Maven and Gradle explicit PR selection share the native executable selector. Target identity
is retained through the decision and execution filters: a namesake in another module or Test task
is not selected implicitly. New executable occurrences are mandatory even when their logical
name already exists. The logical selected-tests list is reporting only. Selection requires a published map and all frozen
revisions; the former local/worktree selection mode has been removed.
Native v3 selection includes all current direct and nested tests in a changed Java test source's
binary family, including siblings and arbitrary nesting depth. This file-level rule does not
require a production coverage edge or a direct test on the outer class. Shared sources select
every runnable target occurrence; deleted identities are excluded. Production-only changes
retain target-specific coverage and setup rules.
Every changed path must have a supported impact rule. Unrepresented test helpers, resources,
build inputs and other unmodelled paths require `FULL_SUITE`, even alongside a precisely
mapped Java change. The reason identifies the path; see [changed-input safety](coverage-map-model.md#changed-input-safety).
Native Gradle `selectTests` and `smartTest` run as separate invocations with strict configuration
caching. Selection reads current file inputs; execution validates the frozen head and effective
target membership again. Configuration-cache hits do not bypass those checks.

Only coverage schema 3 is supported, with ASM as the default on both tools. Both prepared ASM paths derive their
production scope, enforce code-source boundaries, and reject zero instrumentation. An otherwise
valid completed ASM fragment can absorb unreported assigned identities as `COLLECTION_FAILED`
with an audit. Those tests are mandatory while present at head. Missing whole shards still prevent
a new map; absorption is not degraded joining.

The JaCoCo collector shares the project's agent and resets its probes per session. Build-tool-managed
attachment writes to STP-owned data during mapping and project reports/checks are skipped.
Literal agent arguments are not rewritten. ASM coexistence preserves project JaCoCo results in the
qualified configurations. Both collectors retain cross-module production coverage.

## Remaining boundaries

- Effective inventory selection is qualified on the versions in [compatibility](compatibility.md).
- Maven preparation repeats early lifecycle phases when followed by test/verify; side effects must be
  repeatable. Custom provider classpaths and testClassesDirectory remain outside qualification.
- Gradle mapping does not support command-line `--tests`, non-Platform Test tasks or Kotlin
  Multiplatform production scope.
- Async attribution, parallel execution and shared cached contexts retain the limitations in
  [collector boundaries](asm-coverage-mapping-current-state.md). Complete accounting is not a proof
  of causal coverage.
- External orchestration owns checkout, plans and storage. This repository does not establish the
  current state of the companion Jenkins integration repository.

[Historical development snapshots](history/current-development-state.md) retain their original
source and package provenance. They are not release or current integration qualification.
