# ASM logical test context propagation

The runtime attributes method hits to a logical test or setup container, not merely
to a worker thread. Instrumented submission sites capture that context; wrappers
install it while the submitted work runs and restore the worker's prior state on
return or exception. Nested submissions capture the installed context. No owner is
guessed when submission has no test or container context.

## Recognized submission boundaries

The agent recognizes exact invocation descriptors for:

- `Executor.execute` and `ExecutorService.submit` Runnable/Callable overloads;
- `CompletableFuture.runAsync`, `supplyAsync`, `thenApplyAsync` and `thenRunAsync`,
  with or without an explicit executor;
- scheduled executor one-shot and periodic Runnable/Callable submissions;
- common Runnable-bearing `Thread` constructors, and on Java 21 the supported
  virtual-thread start methods;
- application ForkJoin tasks with observed submission and instrumented execution,
  subject to the [ForkJoin limitations](asm-forkjoin-task-propagation.md).

Executor ownership is checked through bytecode hierarchy resolution. Reflection,
method handles, preloaded callers, arbitrary custom scheduling APIs and thread
subclasses overriding `run` are not automatically covered. Context propagation
does not imply support for parallel JUnit execution or a shared cached web context.
Recognizing an invocation does not guarantee transparent task identity; see the
[open executor limitations](#executor-identity-and-open-work).

Superclass calls to `schedule` (Runnable or Callable), `scheduleAtFixedRate` and
`scheduleWithFixedDelay` keep their original special dispatch. The agent wraps the
task argument without replacing the superclass call with a virtual call on the
receiver. This preserves delegating overrides and captures context even when a
helper submits a fresh task directly through `super`, with no outer scheduling call.

## Lifetime and diagnostics

Each functional submission with an active owner gets its own wrapper. The executor
can therefore receive a different object from the application argument. In particular,
`ThreadPoolExecutor.remove(originalTask)` can fail and leave the wrapped task queued;
this can execute work that the same application removes without the agent.

Work captured before a test finishes retains that owner afterwards, but its hits
are recorded as `LATE_EVENT`, not ordinary coverage for a subsequent test. Work for
a closed setup container can emit `ASYNC_SETUP_UNSUPPORTED`. ERROR setup diagnostics
still reject collection. Collector error strings alone are informational; they
must not be confused with that setup-diagnostic rejection mechanism.

Periodic work retains its scheduling owner. Publication does not wait for arbitrary
asynchronous descendants. [Suspension](runtime-test-suspension.md) also does not
cancel captured work: callers must ensure no such work is outstanding before suspending.

Implementation: `ExecutorCallSiteTransformer`, `RuntimeHooks`,
`RuntimeContextService` and `RuntimeEventAggregator`. The
[historical design record](history/asm-context-propagation.md) describes earlier stages.

## Executor identity and open work

**Open:** [executor task identity, issue #61](https://github.com/SAP/smart-test-picker/issues/61).
The current implementation uses call-site wrappers; it does not contain the experimental
stock-pool, delegation or direct-invocation hooks. The 2026-12-22 investigation recommended
deferring all three prototypes. That recommendation does not fix or approve the baseline.
The [dated decision and reproduction record](history/asm-executor-identity-2026-12-22.md)
separates application behavior, exact coverage and publication results.

During ASM collection, an executor or task factory can receive a different task object.
Identity assertions, mock verification and removal by the original reference can behave
differently. If this affects your tests, run the full suite without the mapping agent and
avoid using the affected map to skip tests. A complete map or a nonempty test footprint
does not establish that every asynchronous dependency was captured. There is no verified
automatic full-suite fallback for these cases; switching to JaCoCo was not qualified by
this investigation. Documentation is not an enforceable safety boundary.

The following work remains under issue #61. The checklists are acceptance criteria,
not claims that the current agent or a prototype satisfies them.

| Status and affected path | Observable symptom | Safe action / outstanding acceptance |
| --- | --- | --- |
| Open: queue identity and cleanup | `remove(original)` returns false; rejection handlers receive a wrapper | Use ordinary full tests without ASM mapping. Removal must prevent execution; rejected B must leave accepted A intact; independent B calls must leave queued A intact. |
| Under investigation: forwarding and direct execution | Factories/delegates see substituted arguments; attempted fixes lose worker hits or reject a valid handoff | Do not use affected maps for reduced selection. Preserve exact references and worker hits under the submitting owner, including exceptions; restore B and never publish guessed attribution. |
| Under investigation: recording delegates and verification | A recorded or verified call is mistaken for work that will execute; prototypes retain unresolved captures | Keep full non-agent execution. Distinguish verification without execution from actual delayed work; both the original mock and a real delayed worker must produce the appropriate usable map for supported cases. |
| Open: submit and scheduling identity | Runnable/Callable identity expectations fail even though superclass dispatch is fixed | Keep full non-agent execution for affected tests. Preserve arguments, return values and cancellation; replay the 20 submit and eight scheduling identity cases alongside the 18 superclass-dispatch controls in the dated record. |

### Experimental: queue occurrence context

`-Dstp.executor.queueOccurrence=true`, set on the test JVM before `-javaagent`, enables an
experimental mode for issue #61. It is off by default. The submitting owner is attached to the place
the JDK uses for one accepted submission, not to the task object: an `ArrayBlockingQueue` slot, a
`LinkedBlockingQueue` node, a `SynchronousQueue` handoff, a `ScheduledThreadPoolExecutor` task or a
new worker's first task. The worker activates that owner from `Worker.lock()` to `Worker.unlock()`,
so `beforeExecute`, the task and `afterExecute` share it.

Covered: `ThreadPoolExecutor` and subclasses, including `ScheduledThreadPoolExecutor`, whose queue
is one of those four families, and the `Executors` delegates around them
(`newSingleThreadExecutor`, `newSingleThreadScheduledExecutor`, `unconfigurableExecutorService`).
For these, `execute`, `submit` and `schedule*` call sites pass the original task, so queue
identity, `remove`, rejection handlers and `newTaskFor` see what the application submitted.
`invokeAll`, `invokeAny` and reflective `execute`, which have no call-site wrapper, also get the
correct owner.

Still wrapped as described above: every other receiver, including application and mock executors,
`ForkJoinPool`, `CompletableFuture` stages, virtual threads and pools with other queue types. An
occurrence the agent cannot identify on a covered pool, or a failed owner activation, makes the
fragment incomplete. If any expected JDK hook site is missing, the mode stays inactive and all call
sites wrap. The six JDK classes are transformed for the whole JVM and the bridge is appended to the
bootstrap path, which disables class-data sharing for non-boot classes. Details, hook sites and
limits: [`stp-agent/src/queueBridge/README.md`](../stp-agent/src/queueBridge/README.md).

**Verified for `f9aa4abc`, superclass dispatch only:** the `super.schedule` fix preserves
the original call semantics in its regression cases; [issue #59](https://github.com/SAP/smart-test-picker/issues/59)
is closed. It does not resolve issue #61 or establish general executor identity support.
