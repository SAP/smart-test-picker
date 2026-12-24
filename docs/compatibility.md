# Current compatibility contracts

Artifact versions and wire versions are independent. All STP-owned modules currently use
`0.3.1-SNAPSHOT`.

| Contract | Version | Current use |
| --- | ---: | --- |
| Executable coverage map/fragment | 3 | Canonical build target plus logical identity; multimodule/multitarget Jenkins mapping |
| Executable head inventory | 1 | Exact revision and target-qualified expected identities |
| Executable shard assignment | 1 | Exact revision, shard and target-qualified identities |
| Maven mapping evidence | 2 | Target-qualified observation accounting; independent of coverage schema |
| Execution plan | 1 | `SELECT` or `RUN_ALL`, consumed by Gradle/Maven adapters |
| Jenkins adapter contract | 1 | Exact equality for HPI-bundled adapters |

Only coverage schema 3 is supported. Unsupported or absent file versions fail; there is no logical
schema-2 reader, migration or fallback. Native schema-v3 selection
keeps execution targets through coverage, setup, new-test and unmapped decisions. Its executable head
inventory must match the frozen PR head. The logical selected-tests list is a compatibility view of
the final executable decision, never an input for reconstructing targets. Publication validates native readback directly, without projecting to logical coverage.
Both CLI publication modes support multiple execution targets from the same build tool, without a
wire-format change. Single-target summaries retain `executionTarget`; multi-target summaries instead
contain sorted `executionTargets`. Cross-build-tool maps are not supported.
Native Gradle selection and execution support strict configuration-cache storage and reuse;
the production workflow regression runs on Gradle 8.14 with consecutive frozen PR heads.

The supported Java baseline is 17; all modules use the Java 17 API boundary even when built on a newer JDK.
Gradle inventory/mapping accepts 8.0 to below 10.0, with differentials on 8.14, 9.5.1, 9.7.1 and 9.9.1.
Maven schema-v3 inventory and preparation require Maven 3.9 or later; qualification uses 3.9.15 and
Maven 4 remains untested. Surefire/Failsafe 3.2.5, 3.5.6 and 3.6.1 are qualified; 3.0.0 and 3.1.2 have
defaults-only probes, and 2.22.2 is rejected. A supported version does not remove the topology and
provider limitations in the module READMEs.

Both tools default to ASM for executable mapping. Both tools apply effective provider/task filters to their
v3 inventories, reject widening assignments and partial overload assignments, and share completed-ASM
assignment absorption. JaCoCo mapping isolates build-tool-managed destinations and skips project
coverage consumers; ASM coexistence leaves qualified project JaCoCo results intact. Logical schema-v2 workflows have been removed; independent unversioned APIs remain separate.

This repository does not qualify a current Jenkins integration runtime. Its separate repository owns
its installation and compatibility requirements.
