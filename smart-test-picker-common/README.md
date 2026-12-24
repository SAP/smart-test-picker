# smart-test-picker-common

Shared, build-tool-neutral contracts and engines used by Gradle, Maven, CLI and the Jenkins integration. Legacy unversioned map APIs remain for local compatibility, while production mapping/selection uses the validated executable schema-3 model.

The retained unversioned engines below are separate APIs; the native CLI and build-plugin selection
entry points never fall back to them. Frozen selection does not inspect worktree edits.

## Engines

| Class | Purpose |
|-------|---------|
| `ExecToXmlEngine` | Converts per-test JaCoCo `.exec` files into XML reports |
| `CoverageMapEngine` | Generates the JSON coverage map from XML reports |
| `TestSelectionEngine` | Orchestrates the full 8-step test selection flow |
| `ReportEngine` | Generates the HTML dashboard report |
| `NewTestDetector` | Identifies unmapped/new test classes |

## Coverage contracts

Current versioned contracts include immutable executable target-aware schema-3 coverage, revision-bound head inventories, shard assignments, fragments, setup scopes, unmapped tests, completeness, lifecycle state, deterministic codecs and validation. `ExecutableTestIdentity` combines a canonical build target with a logical `TestIdentity`; identities from different Maven modules or Gradle test tasks are never silently merged.

`CoverageMapContract.SCHEMA_VERSION` is 3, the sole supported coverage schema. Logical coverage models, codecs and selection APIs have been removed. Wire/schema versions are independent of the `0.3.1-SNAPSHOT` artifact version.

## Legacy coverage map (`mapper/`)

### Models

- `CoverageMap` -- top-level model: metadata + testMappings
- `CoverageMapMetadata` -- baseBranch, commitId, timestamp
- `IndexedCoverageMap` -- space-optimized format with integer references

### Reader and Writer

`CoverageMapReader` loads only the independent unversioned maps. Native maps use `ExecutableCoverageMapCodec`. It auto-detects the format:

```java
CoverageMap map = CoverageMapReader.load(new File("coverage-map.json.gz"));
```

Supported formats:
- Plain JSON (detected by standard structure)
- Indexed JSON (detected by presence of `classIndex` field)
- Gzip (detected by `.gz` file extension)

`CoverageMapEngine` writes the map in any of these formats via `indexed` and `gzip` flags.

### Indexed Format

The plain JSON format repeats class/method FQN strings for every test that covers them. With thousands of tests, this causes extreme duplication. The indexed format stores each unique string once:

```json
{
  "metadata": { "baseBranch": "main", "commitId": "abc123", "timestamp": "..." },
  "classIndex": ["com.example.Foo", "com.example.Bar"],
  "methodIndex": ["com.example.Foo#doWork", "com.example.Bar#init"],
  "testMappings": {
    "MyTest#testSomething": { "classes": [0, 1], "methods": [0, 1] }
  }
}
```

This is the legacy indexed format, not the [streaming gzip v3 map](../docs/v3-map-format.md).

### XML Parsing

`CoverageMapperJaxb` uses JAXB (`jakarta.xml.bind`) to parse JaCoCo XML reports. The JAXB model classes in `jacoco/` map to the JaCoCo XML schema:

| Class | XML Element |
|-------|-------------|
| `JacocoReport` | `<report>` (root) |
| `JacocoPackage` | `<package>` |
| `JacocoClass` | `<class>` |
| `JacocoMethod` | `<method>` |
| `JacocoCounter` | `<counter>` |
| `JacocoSessionInfo` | `<sessioninfo>` |
| `JacocoSourceFile` | `<sourcefile>` |
| `JacocoLine` | `<line>` |

## Selection and policy (`selector/`, `policy/`)

The legacy `TestSelector` (not the revision-bound `SchemaTestSelector`) implements dual-granularity selection:

1. Method-level match: if changed methods are known, select only tests covering those methods
2. Safety fallback: if method-level produces zero hits for a class (method not in map), escalates to class-level for that class
3. Class-level fallback: for classes without method-level info, select all covering tests

`SelectionResult` wraps the outcome (FULL_SUITE, SELECTED, or NONE).
`SelectionOutput` is the JSON model for `selected-tests.json`.

The revision-bound selector validates map/inventory compatibility and selects schema-3 executable
identities directly, retaining target-owned coverage, setup scopes, unmapped entries and additions.
`ExplicitPrSelectorFlow.selectExecutable` exposes the native result; `selectFiles` accepts only published native v3 maps and executable inventories. The logical selected-tests list is derived only after the executable decision and must
not be expanded back across the inventory. Maven, Gradle and CLI delegate selection to the same
`SchemaTestSelector`. `CentralFailurePolicy` owns the bounded `CONTINUE`, `RUN_FULL_SUITE`, and
`FAIL_BUILD` decision; CI adapters realize that decision.

The common frozen-diff policy requires every changed path to be accounted for. A Java test
helper without a runnable head test family, a resource, a build input or another unmodelled
path produces `FULL_SUITE` with the offending path and category. This overrides an otherwise
empty or selective result without changing preflight rejection statuses. Supported Java
changes retain precise executable selection; see [the selection safety rules](../docs/coverage-map-model.md#changed-input-safety).

## Remote Store and Local Cache (`store/`)

`RemoteStoreClient` handles HTTP PUT/GET for pushing and pulling coverage maps to a remote store (Nexus, Artifactory, S3, etc.).

`CoverageMapResolver` manages the local file-system cache at `~/.gradle/smart-test-picker/PROJECT_NAME/`:

- `remote-coverage-map.json` -- pulled from CI
- `local-coverage-map.json` -- generated locally

Three selection modes (`PreferMode`):
- `NEAREST` -- picks the map closer to HEAD by commit distance, prefers remote when equal
- `REMOTE` -- always picks remote, falls back to local
- `LOCAL` -- always picks local, falls back to remote

## Change Detection (`change/`)

`GitChangeDetector` uses `git diff` to detect:
- Changed classes (`git diff --name-only`)
- Changed methods (`git diff -U0` with hunk header parsing, requires `*.java diff=java` in `.gitattributes`)
- Changed files and new test classes

## Report Generation (`report/`)

`HtmlReportGenerator` produces a self-contained HTML dashboard with:
- Stat cards (selected/total tests, reduction percentage, changed classes)
- Donut chart visualization
- Coverage matrix (which tests cover which classes)
- Changed code section
- Unmapped test listing with reasons

`SourceCoverageGenerator` creates per-class source coverage HTML pages with line-level highlighting.
