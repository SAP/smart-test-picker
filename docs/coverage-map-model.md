# Coverage map semantic model

The immutable records in `coverage.model` are separate from codecs in `coverage.serialization`.
Only coverage schema 3 is supported. It uses `ExecutableTestIdentity`: a canonical execution
target plus logical identity, so the same test in two build targets remains two executable occurrences.

## Identity

`TestIdentity` retains a qualified binary class name, exact method/feature name and declared parameter
types. The first `#` separates class and method; subsequent `#` belongs to the name. Method names
are nonempty free text except ISO control characters; punctuation such as '.', ';', '[' and '/' is valid.

A nonempty trailing parenthesized suffix is parsed as parameter types only when every trimmed element
matches the supported primitive, qualified binary-name/array or JVM array-descriptor grammar. Original
spelling is retained; `()` is part of a name. This wire format has an accepted ambiguity: a feature
literally named `foo(java.lang.String)`, `foo([I)` or `foo(int)` with no parameters has the same text as a
parameter-bearing identity. A simple default-package type name such as `Foo` is read as name text.
There is no escape format. Production `MethodIdentity` is a distinct class/name/JVM-descriptor triple.

Build filters cannot select one overload by its parameter types. Assignments must include all effective
overloads of each assigned class/method name. Inventory identity remains descriptor-distinct.

## Coverage, setup and missing observations

`TestCoverage` stores sets of covered production classes and methods, an outcome and collection status.
`COLLECTED_EMPTY` is an observed successful empty set; `COLLECTION_FAILED` belongs in unmapped.
For a production-code change, every `PASS / COLLECTED_EMPTY` executable identity still present
in the head inventory is mandatory, alongside direct and setup coverage matches. An empty trace
does not prove independence from the change. This policy is shared by ASM and JaCoCo and retains
the execution target and method signature; it does not change the stored coverage or map format.
An empty diff or test-only change does not activate this rule. Other mandatory-test rules and
`FULL_SUITE` safety fallbacks still apply.
The model can represent a failed outcome separately from collection, but the ASM projector deliberately
puts failed tests into unmapped `FAILED` rather than retaining their partial coverage.

Setup scopes carry class/method coverage, affected containers and an execution target owner. Selection conservatively includes tests in those containers for relevant changes.
Not every modeled setup kind is emitted by every collector.

For native executable selection, a changed Java source identity matches its
exact covered binary class name and nested names separated by a literal `$` in
the class-name segment. For example, changing `example.Price` selects coverage of
`example.Price$Rule`, including deeper, local and anonymous classes. The same rule
applies to direct and setup coverage; setup expansion stays within its affected
containers. Binary names in existing maps and source-derived `changedClasses`
diagnostics are unchanged, so recollection is unnecessary. Selection is conservative:
one changed file may select tests of unchanged nested siblings, and a separate
top-level class with a literal `$` may also match. Exact source ownership of arbitrary
additional top-level classes is not inferred.

## Changed-input safety

Native PR selection evaluates every changed path over the frozen map-to-head interval,
including deletions and both sides of renames. A selective result is allowed only when
each path has a supported impact rule. One unresolved path overrides both `NONE` and
`SELECTED` with `FULL_SUITE`; its reason names the repository-relative path and category.
Explicit full-suite triggers retain precedence. Otherwise the first unresolved path in
lexicographic order determines the reason, and changed-path diagnostics retain the entire diff.
Revision and inventory errors remain rejections, not permission to execute tests.

Java production sources in `src/main/java/` (also Java files in `src/main/groovy/` or
`src/main/kotlin/`), at the root or in a module, retain precise binary-family coverage
selection. A production class with no observed coverage can select no tests only if no other
mandatory rule applies, including the rule for successful empty test coverage.
Each Java source in `src/test/java/` must instead have a represented runnable test family
in the head inventory. An outer class with only nested tests qualifies; a helper without
such a family requires full execution, even if another changed source already selects tests.
Deleted identities are never restored to the runnable set.

Production and test resources, build inputs, unsupported languages and unclassified paths
require full execution by default, including a resource whose filename ends in `.java`.
Custom source layouts without a supported ownership rule also require full execution;
a generic `src/` directory alone does not establish production ownership. There is no
extension-based ignore list. The map does not model helper-to-test or resource-to-test
dependencies, so these changes can run more tests than their actual impact requires.

## Non-execution and absorption

Completed, otherwise valid ASM target fragments absorb assigned identities absent from both mapped and
unmapped as `COLLECTION_FAILED`. Maven and Gradle use the same audit/merge rule. The audit remains on
the rewritten target fragment (and Maven evidence), not the generic joined map. It records
`ASSIGNED_TEST_NOT_REPORTED`, identities, count and `executionObserved=false`.
Paired-directory CLI joining has a separate `ASSIGNED_NOT_REPORTED` reason for its list complement.

Unmapped tests still present at head are mandatory in selection until a later map covers them.
`SKIPPED` observations provide positive non-execution evidence; an absent observation cannot do so.
Both collectors propagate skipped or assumption-aborted containers to unstarted inventoried tests,
including method templates without invocation children. Already observed tests retain their outcomes.
All Maven/Gradle schema-v3 collector paths include these skipped identities in fragments; Maven keeps
them in `NON_EXECUTED`, outside executed coverage owners. Maven JaCoCo execution sidecars take
precedence over non-execution markers. Coverage schema-v1/v2 readers and writers are not available.

## Completeness and publication

Expected identities and shard assignments are authoritative inputs, not inferred from successful
test counts. Accounted identities include mapped, non-SKIPPED unmapped and explicitly declared
non-execution. Completeness requires empty missing/unexpected/duplicate-test sets and empty
missing/duplicate-shard sets. The joiner also rejects unexpected shards and invalid partitions.
There is no degraded-map publication mode.

Only validated published maps are selection inputs. Missing whole shards, incomplete collection,
bad bindings or contradictory ownership do not become accepted through absorption.
Complete accounting is not a guarantee of causal attribution or unobserved code-path coverage.

See [wire schemas](coverage-map-schema.md), [v3 encoding](v3-map-format.md) and
[collector boundaries](asm-coverage-mapping-current-state.md).
The [original schema design](history/coverage-map-model.md) is retained as history.
