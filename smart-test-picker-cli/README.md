# smart-test-picker-cli

Standalone command-line tool for the coverage pipeline, built with [picocli](https://picocli.info/). Designed for environments where Gradle or Maven are not available (e.g. custom platforms with Ant builds).

For schema 3 use `join-fragments` and explicit-PR `select-tests` with an executable head inventory.
The shaded artifact is published as `com.sap.oss.smart-test-picker:smart-test-picker-cli:0.3.0-SNAPSHOT`;
run it with `java -jar`. See the [end-to-end quick start](../README.md#quick-start-cli-join-and-selection)
and [complete option reference](../docs/configuration-reference.md#cli-commands-and-options).
`generate-map`, `merge-maps`, `query`, `generate-report` and `refreshed-report` use legacy map/report
structures, not the streaming schema-v3 map. Remote push/pull transports bytes without converting formats.

## Subcommands

### join-fragments

Joins schema-v3 shard fragments into one verified, published map, preserving all execution targets
of one build tool. Multiple Maven modules or Gradle Test tasks need no opt-in; single-target Ant
usage is unchanged. Mapped, unmapped and skipped identities must belong to their reporting shard,
and each setup owner must be a target assigned to that shard.
The paired-directory mode needs only the shard directory, its expected pair count, and an output path:

```bash
smart-test-picker join-fragments \
    --dir /path/to/shards \
    --expected-shards 36 \
    --output /path/to/published-map.json
```

Each `fragment-<name>.json` must have a `tests-<name>.json` partner containing an
`ExecutableShardAssignment` v1 test list. Missing partners and non-hidden stray files fail;
dot-prefixed files are skipped and logged. Only in this mode,
assigned tests absent from an existing fragment become `ASSIGNED_NOT_REPORTED` unmapped entries and
are mandatory for selection. See [paired-mode rules and validation](../docs/join-fragments-paired-directory.md).

The existing separate-input mode remains available and cannot be combined with `--dir`:

Assignments and the executable head inventory must describe the same revision and exact test partition.
Missing, duplicate or incomplete shards fail without replacing an existing map.
Explicit `SKIPPED` fragment entries supply positive non-execution evidence only for identities in the
reporting shard's assignment; identities missing from every fragment still fail the join.

```bash
smart-test-picker join-fragments \
    --fragments-dir /path/to/fragments \
    --assignments-dir /path/to/assignments \
    --head-inventory /path/to/head-inventory.json \
    --output /path/to/published-map.json
```

All four options in the separate-input example are required. The command prints a JSON summary and verifies the staged file through
the production codec and selector loader before atomically replacing the destination. See
[the contract and validation report](../docs/join-fragments-cli.md) for input rules, provenance,
failure handling and measured results. This command does not change `select-tests` behavior.

A single-target summary retains `"executionTarget": "maven:."`. A multi-target summary instead
contains a sorted `"executionTargets": ["maven:module-a", "maven:module-b"]` array, including targets
whose tests are only unmapped or skipped. The coverage-map wire format is unchanged.

### exec-to-xml

Converts per-test JaCoCo `.exec` files into XML reports.

```bash
smart-test-picker exec-to-xml \
    --exec-dir /path/to/exec-files \
    --output-dir /path/to/xml-output \
    --platform-home /path/to/platform \
    --threads 8
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--exec-dir` | Yes | Directory containing `.exec` files |
| `--output-dir` | Yes | Output directory for XML reports |
| `--platform-home` | No | Platform home (auto-discovers classes directories) |
| `--classes-dir` | No | Compiled classes directory (repeatable) |
| `--source-dir` | No | Java source directory for report references |
| `--threads` | No | Parallel threads (default: CPU count) |

**Platform auto-discovery** (`--platform-home`): Scans three locations for compiled classes:
1. `<platformHome>/ext/<extension>/classes/` -- bundled extensions
2. Paths from `extensions.xml` `<path>` elements with `${PLATFORM_BIN_DIR}` resolution
3. `<platformHome>/bootstrap/classes/` -- bootstrap compilation output

### generate-map

Generates a JSON coverage map from per-test JaCoCo XML reports.

```bash
smart-test-picker generate-map \
    --xml-dir /path/to/xml-reports \
    --output coverage-map.json \
    --project-dir /path/to/project \
    --base-branch main \
    --indexed --gzip
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--xml-dir` | Yes | Directory containing per-test JaCoCo XML reports |
| `--output` | Yes | Output JSON file path |
| `--project-dir` | No | Project root for git metadata (default: current dir) |
| `--base-branch` | No | Base branch name for metadata (default: main) |
| `--indexed` | No | Use indexed format (integer references, much smaller) |
| `--gzip` | No | Compress output with gzip |

### select-tests

Selects tests impacted by code changes using the coverage map and git diff, through the validated
logical or explicit-PR selector flow.

Schema-v2 CLI selection continues to require `--head-inventory <file>`. Unlike Gradle and Maven, the
standalone CLI has no authoritative test runtime classpath and does not attempt discovery. Local mode
accepts the legacy bare-array inventory for compatibility.

The coverage map can be provided explicitly via `--map`, or resolved automatically from the local cache (`~/.gradle/smart-test-picker/PROJECT_NAME/`). When using the cache, `--prefer-map` controls which map is preferred.

```bash
# Using local cache (recommended for developers)
smart-test-picker select-tests \
    --project-dir /path/to/project \
    --head-inventory /path/to/head-inventory.json \
    --output /path/to/selected-tests.json

# Explicit map file
smart-test-picker select-tests \
    --map /path/to/coverage-map.json.gz \
    --project-dir /path/to/project \
    --head-inventory /path/to/head-inventory.json \
    --output /path/to/selected-tests.json \
    --format json \
    --full-suite-trigger "build.gradle" \
    --full-suite-trigger "gradle.properties"

# Frozen explicit PR selection (schema 2 or 3, with a matching inventory)
smart-test-picker select-tests \
    --map /path/to/coverage-map.json \
    --head-inventory /path/to/head-inventory.json \
    --project-dir /path/to/project \
    --integration-revision <full-commit-id> \
    --pr-base-revision <full-commit-id> \
    --pr-head-revision <full-commit-id> \
    --output /path/to/explicit-result.json
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--map` | No | Coverage map file (JSON, indexed, or gzip). If not provided, resolves from local cache. |
| `--prefer-map` | No | Map selection mode when using cache: `nearest` (default), `remote`, `local` |
| `--project-dir` | No | Project root for git commands (default: current dir) |
| `--output` | Yes | Output file for selected tests |
| `--format` | No | Output format: `json` (default), `txt`, `ant` |
| `--max-commit-distance` | No | Max commits before map is stale (default: 500) |
| `--full-suite-trigger` | No | Glob pattern that forces full suite (repeatable) |
| `--test-classes-dir` | No | Deprecated; does not replace the required head inventory |
| `--head-inventory` | Schema 2 or 3 | Exact logical or executable head test inventory JSON |
| `--integration-revision` | Explicit PR | Frozen full integration commit ID |
| `--pr-base-revision` | Explicit PR | Frozen full PR base commit ID |
| `--pr-head-revision` | Explicit PR | Frozen full PR head commit ID |

Supplying any explicit revision enables explicit PR mode and requires all three revisions, `--map`,
`--head-inventory`, and JSON output. Map and inventory revisions come only from their artifacts. The
inventory must be the authoritative complete logical or executable test set at the frozen head
revision; a legacy revisionless array is rejected in this mode.

For schema 3, selection retains the execution target throughout analysis. The result's
`selectionOutput.selectedExecutableTests` is the authoritative sorted list; `selectedTests`
is only its logical compatibility view. New target occurrences are mandatory even when a
namesake test already exists in another target. Unmapped diagnostic keys are target-qualified,
and setup coverage affects only head containers owned by that setup scope's target.

**Map selection modes (`--prefer-map`):**

- `nearest` (default) -- picks the cached map whose commitId is closest to HEAD. If both maps have equal distance, prefers remote (more complete, CI-generated).
- `remote` -- always uses the remote map. Falls back to local if remote is missing.
- `local` -- always uses the local map. Falls back to remote if local is missing.

**Output formats:**

- `json` -- standard `SelectionOutput` JSON, compatible with Gradle/Maven plugins:
  ```json
  {
    "status": "SELECTED",
    "reason": "42 tests selected out of 5755 total",
    "selectedTests": ["TestClass#method1", "TestClass#method2"],
    "unmappedTests": {"NewTest": "New test -- added after coverage map"}
  }
  ```
- `txt` -- one test per line (selected + unmapped), for shell scripts
- `ant` -- Ant format: `TestClass#method1+method2,OtherTest#method3`

Explicit PR JSON has a small envelope. Its top-level `status` is one of `SELECTED`, `NONE`,
`FULL_SUITE`, `BASE_OUT_OF_DATE`, or `ERROR`. Normal selector outcomes also contain the unchanged
`SelectionOutput` as `selectionOutput`; the two preflight failure statuses do not. Successfully
written structured outcomes use exit code 0, including `BASE_OUT_OF_DATE` and `ERROR`; argument errors
use 2 and output-write failures use 1.

### generate-report

Generates an HTML dashboard report from a coverage map and selection results.

```bash
smart-test-picker generate-report \
    --map /path/to/coverage-map.json.gz \
    --selected-tests /path/to/selected-tests.json \
    --output /path/to/report/index.html \
    --project-dir /path/to/project
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--map` | Yes | Coverage map file (JSON, indexed, or gzip) |
| `--selected-tests` | Yes | Selected tests JSON file (output of `select-tests`) |
| `--output` | Yes | Output HTML report file |
| `--xml-dir` | No | Per-test JaCoCo XML reports directory (for source coverage pages) |
| `--source-dir` | No | Java source directory (for source coverage pages) |
| `--project-dir` | No | Project root for git commands (default: current dir) |
| `--max-commit-distance` | No | Max commit distance for display (default: 500) |
| `--class-level-selection` | No | Enable class-level expansion section in report |

The report includes stat cards, donut charts, coverage matrix, changed code listing, unmapped tests, and optionally per-class source coverage pages (when `--xml-dir` and `--source-dir` are provided).

### query

Searches the coverage map for debugging and exploration.

```bash
# Show map statistics
smart-test-picker query --map coverage-map.json.gz --stats

# Find coverage for a specific test
smart-test-picker query --map coverage-map.json.gz \
    --test "com.example.MyTest#testSomething"

# Find all tests covering a class
smart-test-picker query --map coverage-map.json.gz \
    --class com.example.MyService

# Find all tests covering a method
smart-test-picker query --map coverage-map.json.gz \
    --method "com.example.MyService#doWork"

# Substring search across tests, classes, and methods
smart-test-picker query --map coverage-map.json.gz --grep ItemModel
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--map` | Yes | Coverage map file (JSON, indexed, or gzip) |
| `--test` | One of these | Show coverage for a specific test |
| `--class` | One of these | Find tests covering a class |
| `--method` | One of these | Find tests covering a method |
| `--grep` | One of these | Substring search (case-insensitive) |
| `--stats` | One of these | Show aggregate statistics |

The query command reads the legacy plain, indexed and gzip representations, not schema-v3 maps.

### pull-map

Pulls a coverage map from a remote HTTP store and saves it to the local cache at `~/.gradle/smart-test-picker/PROJECT_NAME/remote-coverage-map.json` (default) or a custom location via `--output`.

```bash
# Default: saves to local cache
smart-test-picker pull-map \
    --url https://my-server.example.com/coverage-store \
    --branch main \
    --project-dir /path/to/project \
    --user admin --password secret

# Custom output location
smart-test-picker pull-map \
    --url https://my-server.example.com/coverage-store \
    --branch main \
    --output /tmp/coverage-map.json \
    --user admin --password secret
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--url` | Yes | Remote store base URL |
| `--branch` | No | Base branch name (default: main) |
| `--output` | No | Output file path (default: local cache) |
| `--project-dir` | No | Project root directory (default: current dir) |
| `--user` | No | HTTP Basic Auth username |
| `--password` | No | HTTP Basic Auth password |

### push-map

Pushes a coverage map to a remote HTTP store.

```bash
smart-test-picker push-map \
    --url https://my-server.example.com/coverage-store \
    --branch main \
    --input /tmp/coverage-map.json \
    --user admin --password secret
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--url` | Yes | Remote store base URL |
| `--branch` | No | Base branch name (default: main) |
| `--input` | Yes | Coverage map file to upload |
| `--user` | No | HTTP Basic Auth username |
| `--password` | No | HTTP Basic Auth password |

### refreshed-report

One-shot pipeline for custom platform developers: selects impacted tests, runs them via `ant unittests` with JaCoCo per-test splitting, converts `.exec` files to XML, and generates an HTML report with line-level source coverage -- all in a single command.

**Prerequisites:** JaCoCo per-test splitting and method-level test execution must be active on the target platform.

```bash
smart-test-picker refreshed-report \
    --map /tmp/test-coverage-map-indexed.json \
    --platform-home /path/to/platform \
    --exec-dir /tmp/jacoco-exec/ \
    --output /tmp/smart-report/index.html \
    --java-home "$JAVA_HOME"
```

**Options:**

| Option | Required | Description |
|--------|----------|-------------|
| `--map` | Yes | Coverage map file (JSON, indexed, or gzip) |
| `--platform-home` | Yes | Platform home directory (e.g. `bin/platform/`) |
| `--exec-dir` | No | Directory for JaCoCo per-test `.exec` files (default: `/tmp/jacoco-exec/`) |
| `--output` | No | Output HTML report file (default: `build/reports/smart-test-picker/index.html`) |
| `--max-commit-distance` | No | Max commits before map is stale (default: 500) |
| `--threads` | No | Parallel threads for exec-to-xml conversion (default: CPU count) |
| `--skip-tests` | No | Skip test execution (use existing `.exec` files) |
| `--java-home` | No | Java home for ant (default: `JAVA_HOME` env var) |

**Pipeline steps:**
1. Select tests impacted by code changes (coverage map + git diff)
2. Discover platform extension directories (classes + sources)
3. Run selected tests via `ant unittests` with method-level filtering
4. Convert per-test `.exec` files to XML reports (only for selected tests)
5. Generate HTML dashboard with line-level source coverage for changed classes

## Local Coverage Map Cache

The CLI maintains a local cache of coverage maps at `~/.gradle/smart-test-picker/PROJECT_NAME/` with two slots:

```
~/.gradle/smart-test-picker/
  myproject/
    remote-coverage-map.json    <- pulled from CI via pull-map
    local-coverage-map.json     <- generated locally via generate-map --cache
```

**PROJECT_NAME** is derived from the project directory basename.

**Typical developer workflow:**

```bash
# One-time setup: pull baseline map from CI
smart-test-picker pull-map --url https://ci-server/coverage-store --project-dir .

# Daily use: select tests (auto-resolves from cache)
smart-test-picker select-tests --project-dir . --output selected.json
```

The `select-tests` command automatically resolves the map from cache when `--map` is not provided. Use `--prefer-map` to control which map is preferred when both exist.

## End-to-End Pipeline

The full pipeline on a non-Gradle project (e.g. custom platform with Ant):

```bash
# 1. Convert per-test .exec files to XML reports
smart-test-picker exec-to-xml \
    --exec-dir /path/to/exec-files \
    --output-dir /tmp/xml-reports \
    --platform-home /path/to/platform

# 2. Build coverage map from XML reports
smart-test-picker generate-map \
    --xml-dir /tmp/xml-reports \
    --output /tmp/coverage-map.json \
    --project-dir /path/to/project \
    --indexed --gzip

# 3. Select tests impacted by code changes
smart-test-picker select-tests \
    --map /tmp/coverage-map-indexed.json.gz \
    --project-dir /path/to/project \
    --output /tmp/selected-tests.json

# 4. Generate HTML report
smart-test-picker generate-report \
    --map /tmp/coverage-map-indexed.json.gz \
    --selected-tests /tmp/selected-tests.json \
    --output /tmp/report/index.html \
    --project-dir /path/to/project

# 5. Open report
open /tmp/report/index.html
```

## Building

```bash
./gradlew :smart-test-picker-cli:build

# Run via Gradle
./gradlew :smart-test-picker-cli:run --args="query --map map.json --stats"

# Or build a distribution
./gradlew :smart-test-picker-cli:installDist
./smart-test-picker-cli/build/install/smart-test-picker-cli/bin/smart-test-picker-cli --help
```
