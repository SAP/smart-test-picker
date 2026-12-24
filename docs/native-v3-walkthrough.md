# From an ordinary build to a selected test run

This walkthrough uses the same [small Java/JUnit example](../examples/native-v3/) in two independent
Git repositories. `TaxTest#direct` exercises `Tax`; `OtherTest$Details#nested` exercises `Other`.
The latter is a JUnit `@Nested` test. Each baseline has two executable identities.

Use Java 17 or 21, Maven 3.9.15 on `PATH`, Git and a Bash or Zsh shell. The source checkout supplies
Gradle 8.14. Dependency downloads need Maven Central and the Gradle distribution/plugin repositories.
No Python, signing key, Portal account or externally published STP release is needed.

## Prepare local artifacts and two clean consumers

Start in the STP source checkout. These commands stage **local** artifacts; they do not upload them.
`0.3.1-SNAPSHOT` is the development version and must be built locally. The examples resolve it
from the `STP_REPOSITORY` file repository, not Maven Central or the Plugin Portal. For a released
installation, use the [published 0.3.0 instructions](https://github.com/SAP/smart-test-picker/tree/v0.3.0).
Do not mix artifacts from different builds.

```sh
export STP_ROOT="$PWD"
export DEMO="$STP_ROOT/outputs/native-v3-walkthrough"
export STP_REPOSITORY="$STP_ROOT/build/readiness/staging"
export GRADLE_USER_HOME="$DEMO/gradle-home"
STP_VERSION="$(sed -n 's/^stpVersion=//p' gradle.properties)"
export STP_CLI="$STP_ROOT/smart-test-picker-cli/build/libs/smart-test-picker-cli-$STP_VERSION-all.jar"
STP_GOAL="com.sap.oss.smart-test-picker:smart-test-picker-maven:$STP_VERSION"
mkdir -p "$DEMO"
./gradlew stageReadinessArtifacts :smart-test-picker-cli:shadowJar --no-daemon
mkdir "$DEMO/gradle" "$DEMO/maven"
cp -R examples/native-v3/. "$DEMO/gradle/"
cp -R examples/native-v3/. "$DEMO/maven/"
for consumer in "$DEMO/gradle" "$DEMO/maven"; do
  git -C "$consumer" init -q
  git -C "$consumer" config user.name Demo
  git -C "$consumer" config user.email demo@example.invalid
  git -C "$consumer" config commit.gpgsign false
  git -C "$consumer" config tag.gpgsign false
  git -C "$consumer" add .
  git -C "$consumer" commit -qm 'Passing baseline'
done
export MAVEN_OPTS="-Dmaven.repo.local=$DEMO/maven-cache"
java -jar "$STP_CLI" --help
java -jar "$STP_CLI" join-fragments --help
java -jar "$STP_CLI" select-tests --help
```

Choose a new `DEMO` directory when repeating the rehearsal. The consumers resolve STP from the
staged repository, not `mavenLocal()` or a TestKit plugin classpath. The Maven local dependency cache
is also isolated, and `.mvn/maven.config` selects empty user/global settings so personal mirrors and
profiles cannot change this example. The packaged CLI above has an `-all.jar` suffix; the artifact published under
`com.sap.oss.smart-test-picker:smart-test-picker-cli:0.3.1-SNAPSHOT` has no classifier.

The example's Maven plugin descriptor is `com.sap.oss.smart-test-picker:smart-test-picker-maven`;
the Gradle plugin ID is `com.sap.oss.smart-test-picker`. Maven fragment finalization is bound only in
the `mapping` profile. The profile is **not** active in an ordinary build or selected execution.

## Gradle: baseline, assignment and published map

```sh
cd "$DEMO/gradle"
G=("$STP_ROOT/gradlew" --no-daemon --no-configuration-cache)
"${G[@]}" help test build
grep -h '<testcase ' build/test-results/test/TEST-*.xml
R="$(git rev-parse HEAD)"
"${G[@]}" generateGradleExecutableHeadTestInventory -Dstp.revision="$R"
cat build/executable-head-test-inventory.json
"${G[@]}" writeStpAssignment
printf '%s\n' "$R" > .stp/baseline-revision
"${G[@]}" generateSmartTestMapping -Dstp.revision="$R" -Dstp.shardId=0 \
  -Dstp.executableAssignment=.stp/pairs/tests-0.json
cp build/stp/executable-fragment.json .stp/pairs/fragment-0.json
java -jar "$STP_CLI" join-fragments --dir .stp/pairs --expected-shards 1 \
  --output build/test-coverage-map.json
"${G[@]}" inspectStpMap
```

`writeStpAssignment` and `inspectStpMap` are tasks in this **example build**, not STP CLI commands.
The first calls the public `ExecutableTestSharder` and `ExecutableShardAssignmentCodec`. It retains
the inventory's revision, execution targets and exact identities; with one shard its ID is `0`.
The second reads the joined gzip map with `ExecutableCoverageMapCodec`.

Expect `PUBLISHED`, `complete=true`, revision `R`, two mapped identities and no unmapped identities:

```text
gradle::test::example.TaxTest#direct
gradle::test::example.OtherTest$Details#nested
```

Mapping executes the real `:test` task with the ASM agent, then aggregates its fragment. Joining
validates ownership and completeness and reopens the written file. Do not put the output map in the
paired input directory; that directory contains only `tests-0.json` and `fragment-0.json`.

## Gradle: change, select and execute

Make a behavior-preserving production change and commit it. The comparison is between Git commits,
not an uncommitted editor buffer. `R` remains the frozen integration revision and PR base.

```sh
sed 's/return 1;/return Math.abs(-1);/' src/main/java/example/Tax.java > .stp/Tax.java
mv .stp/Tax.java src/main/java/example/Tax.java
git add src/main/java/example/Tax.java
git commit -qm 'Change Tax implementation'
H="$(git rev-parse HEAD)"
"${G[@]}" generateGradleExecutableHeadTestInventory -Dstp.revision="$H"
java -jar "$STP_CLI" select-tests --map build/test-coverage-map.json \
  --project-dir . --head-inventory build/executable-head-test-inventory.json \
  --integration-revision "$R" --pr-base-revision "$R" --pr-head-revision "$H" \
  --output .stp/decision.json
cat .stp/decision.json
"${G[@]}" selectTests -Ddemo.integration="$R" -Ddemo.base="$R" -Ddemo.head="$H"
rm -rf build/test-results/test
"${G[@]}" smartTest -Ddemo.integration="$R" -Ddemo.base="$R" -Ddemo.head="$H" --rerun-tasks
if [ -d build/test-results/test ]; then
  find build/test-results/test -name 'TEST-*.xml' -exec grep '<testcase ' {} \;
fi
rm -rf build/test-results/test
"${G[@]}" help test build --rerun-tasks
grep -h '<testcase ' build/test-results/test/TEST-*.xml
```

The CLI decision and `selectTests` do **not** execute tests. Expect `SELECTED` with only
`gradle::test::example.TaxTest#direct`. `smartTest` validates the native Gradle decision and executes
the original target `:test` with that selection. Run `selectTests` and `smartTest` separately.
The CLI preview is not an input file for `smartTest`; both selectors use the common native v3 API.
Fresh XML must contain only `TaxTest/direct()`. The following ordinary build must contain both tests.
Deleting just the result directory before inspection prevents old XML from masquerading as execution.

For strict configuration-cache verification, replace `--no-configuration-cache` in `G` with
`--configuration-cache --configuration-cache-problems=fail`. Run each selection/execution command
twice, using `--rerun-tasks` on execution to observe tests again; expect cache reuse on the second
invocation. Repeat after a new committed production change with the new full `H`. A reused cache
must not preserve the previous revision's decision. The established multi-target regression
`GradlePublishedWorkflowFunctionalTest.publishedCoverageDrivesConsecutiveHeadsWithStrictCacheReuse`
covers consecutive A, B, both and NONE decisions through actual published maps and execution.

## Maven: baseline, assignment and published map

The same example sources live in the independent Maven checkout. Its one-shard assignment is made
by the same example Gradle build task, reading the **Maven** inventory. This requires the supplied
Gradle wrapper even on the Maven route; there is no invented Maven or CLI sharding goal.

```sh
cd "$DEMO/maven"
G=("$STP_ROOT/gradlew" --no-daemon --no-configuration-cache)
mvn -B verify
grep -h '<testcase ' target/surefire-reports/TEST-*.xml
R="$(git rev-parse HEAD)"
mvn -B process-test-classes "${STP_GOAL}:generate-reactor-head-test-inventory" \
  -DsmartTestPicker.prHeadRevision="$R"
cat .stp/head-test-inventory.json
"${G[@]}" writeStpAssignment -PinventoryFile=.stp/head-test-inventory.json
printf '%s\n' "$R" > .stp/baseline-revision
mvn -B -Pmapping "${STP_GOAL}:prepare-reactor-executable-mapping" verify \
  "${STP_GOAL}:aggregate-reactor-coverage-fragment" \
  -DsmartTestPicker.testsFile=.stp/pairs/tests-0.json \
  -DsmartTestPicker.revision="$R" -DsmartTestPicker.shardId=0 \
  -DsmartTestPicker.fragmentOutput=.stp/pairs/fragment-0.json \
  -DsmartTestPicker.evidenceOutput=.stp/evidence.json
java -jar "$STP_CLI" join-fragments --dir .stp/pairs --expected-shards 1 \
  --output target/test-coverage-map.json
"${G[@]}" inspectStpMap -PmapFile=target/test-coverage-map.json
```

Expect `PUBLISHED`, `complete=true`, revision `R`, two mapped identities and no unmapped identities:

```text
maven:.::example.TaxTest#direct
maven:.::example.OtherTest$Details#nested
```

Maven preparation compiles through `test-compile`; `verify` repeats those early phases and runs the
assigned tests once. Early-phase plugins with side effects must tolerate repeated execution. ASM is
the default on both tools; this example needs no JaCoCo agent or explicit include prefixes.

## Maven: change, select and execute

```sh
sed 's/return 1;/return Math.abs(-1);/' src/main/java/example/Tax.java > .stp/Tax.java
mv .stp/Tax.java src/main/java/example/Tax.java
git add src/main/java/example/Tax.java
git commit -qm 'Change Tax implementation'
H="$(git rev-parse HEAD)"
mvn -B process-test-classes "${STP_GOAL}:generate-reactor-head-test-inventory" \
  -DsmartTestPicker.prHeadRevision="$H"
java -jar "$STP_CLI" select-tests --map target/test-coverage-map.json \
  --project-dir . --head-inventory .stp/head-test-inventory.json \
  --integration-revision "$R" --pr-base-revision "$R" --pr-head-revision "$H" \
  --output .stp/decision.json
cat .stp/decision.json
rm -rf target/surefire-reports
mvn -B test-compile "${STP_GOAL}:smart-test" \
  -DsmartTestPicker.integrationRevision="$R" -DsmartTestPicker.prBaseRevision="$R" \
  -DsmartTestPicker.prHeadRevision="$H"
if [ -d target/surefire-reports ]; then
  find target/surefire-reports -name 'TEST-*.xml' -exec grep '<testcase ' {} \;
fi
rm -rf target/surefire-reports
mvn -B verify
grep -h '<testcase ' target/surefire-reports/TEST-*.xml
```

Expect `SELECTED` with only `maven:.::example.TaxTest#direct`. Unlike the CLI preview,
`smart-test` **selects and executes** tests. It reads `target/test-coverage-map.json`, discovers the
current executable inventory and writes `target/explicit-pr-selection-result.json` and
`target/selected-tests.json`. Fresh Surefire XML must contain only `TaxTest/direct`; the subsequent
ordinary `verify` must contain both tests. Do not activate `mapping` during selection or a full run.

## Failure, NONE and nested controls

In each consumer, keep its baseline map. Reload that consumer's saved full baseline revision `R`
when switching directories. Run these controls independently, restoring only the demo Java files
before each change:

```sh
R="$(cat .stp/baseline-revision)"
git restore --source="$R" -- src/main/java src/test/java
git add src/main/java src/test/java
git commit --allow-empty -qm 'Restore baseline Java sources'
```

For each row, commit the indicated change, set `H="$(git rev-parse HEAD)"`, then repeat the tool's
head inventory, CLI preview, native selection/execution and ordinary full-run commands above with
the **original** `R`. Remove provider results before each execution. No new map is collected.

| Change relative to `R` | CLI decision | Actual selected execution | Ordinary full execution |
| --- | --- | --- | --- |
| Restore baseline sources, no further change | `NONE`, empty list | No tests; exit 0 | Both tests pass |
| In `Tax.java`, replace `return 1;` with `return 2;` | `SELECTED`, `TaxTest#direct` | That test fails; non-zero exit | Both tests run; same failure |
| In `OtherTest.java`, replace `assertEquals(1, Other.value())` with `assertEquals(Math.abs(-1), Other.value())` | `SELECTED`, `OtherTest$Details#nested` | Only nested test passes | Both tests pass |

A `NONE` run should leave no fresh test cases, not a recycled XML report. For the failing control,
inspect the command's exit immediately (`echo $?`) and the failing XML, then continue deliberately;
CI must not swallow that failure. Restore the passing baseline sources when finished and repeat
ordinary builds. No assignment, revision argument or residual selected filter is required there.
The changed outer Java test file conservatively selects its inventoried nested family; it does not
require a direct `@Test` method on the outer class.

## CI decisions and safety

Parse the CLI JSON `status` before authorizing any execution. A successful write of a decision can
return exit 0 even for `ERROR` or `BASE_OUT_OF_DATE`. A non-zero CLI exit also blocks execution.
Do not treat a missing decision, a null selection or an unknown status as `NONE`.

| CLI status | CI action |
| --- | --- |
| `SELECTED` | Run native execution at the same frozen revisions; preserve the build/test exit code. |
| `NONE` | No tests required by this decision. Record it explicitly; do not reuse old reports. |
| `FULL_SUITE` | Run all tests under the original build selection. Never apply a partial list. |
| `BASE_OUT_OF_DATE` | Block verification; update the PR with integration, freeze revisions again and retry. |
| `ERROR` | Fail verification and investigate. Do not authorize a selected run. |

Plugin result envelopes use `status=SELECTION_RESULT` with the inner
`selectionOutput.status` for `SELECTED`, `NONE` or `FULL_SUITE`. They are not identical to the CLI
envelope. Maven `smart-test` fails for stale-base and error decisions and clears previous execution
filters. Gradle `selectTests` can return normally on a stale base, but clears the executable plan;
`smartTest` rejects it. A selector-only task's exit is not proof of an authorized execution.

Freeze full integration, PR-base and head SHAs, with a matching head inventory and valid baseline
map. For this single-branch demo integration and PR base are both `R`; in CI they are separately
supplied inputs. Run only on a clean, committed checkout. Uncommitted changes are not selected.

Current safety handling forces `FULL_SUITE` for changed test helpers, resources and other changed
inputs not covered by the Java source ownership model. It does not infer a helper/resource
dependency graph. Do not claim those inputs are safe to omit or change the fallback into `NONE`.
Coverage is observed execution, not a guarantee of every possible runtime path. The walkthrough
proves execution and failure propagation, not a measured CI speedup.

For multi-target builds, filter details and other supported options see the
[Gradle reference](../smart-test-picker/README.md), [Maven reference](../smart-test-picker-maven/README.md),
[CLI reference](../smart-test-picker-cli/README.md) and [join contract](join-fragments-cli.md).
