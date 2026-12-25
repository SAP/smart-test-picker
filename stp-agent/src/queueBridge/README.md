# Queue occurrence context (opt-in experiment)

Not a production feature. Enable with `-Dstp.executor.queueOccurrence=true` before
`-javaagent:.../stp-agent.jar=...`. Without the flag the agent's behaviour is unchanged apart from the
manifest capability `Can-Retransform-Classes: true`.

The submitting owner (test, JUnit container, shared setup snapshot) is attached to the place the JDK uses
for one accepted submission, never to the task reference:

| JDK class (global to the JVM) | Hooked methods | Carrier |
|---|---|---|
| `ArrayBlockingQueue` | `enqueue`, `dequeue`, `removeAt`, `bulkRemoveModified` (compaction move), `drainTo` and `circularClear` (slot stores) | shadow arrays keyed weakly by `items[]` |
| `LinkedBlockingQueue` | `enqueue`, `dequeue` | weak map keyed by node |
| `SynchronousQueue` | public `put`, `offer`, `take`, `poll` | envelope while in transit, always unwrapped |
| `ScheduledThreadPoolExecutor$DelayedWorkQueue` | `offer(Runnable)`, `finishPoll`, `setIndex` | weak map keyed by the scheduled task |
| `ThreadPoolExecutor$Worker` | constructor | first task's owner, weak map keyed by worker |
| `ThreadPoolExecutor` | `getTask` (around `poll`/`take`), `runWorker` (entry, after `Worker.lock()`, before each `Worker.unlock()`) | binds the dequeued occurrence; one owner for `beforeExecute`, the task and `afterExecute` |

Every instance of these classes runs the hooks; non-Runnable elements return before any map access, and
only `ThreadPoolExecutor.getTask` records a dequeued occurrence. Queues of other families
(`PriorityBlockingQueue`, deques, transfer and delay queues, custom implementations) are untouched and
their pools keep call-site wrapping.

Call sites of `execute`/`submit`/`schedule*`, including `super.schedule*` inside a subclass, decide at
runtime: after unwrapping `Executors` delegates, a `ThreadPoolExecutor` (or subclass) with a supported
queue receives the original task; every other receiver keeps the existing wrapper. The decision reads
private fields only; no overridable pool method runs. Each class must contain exactly the expected
number of hook sites (identical on JDK 17 and 21). Any difference leaves that class untransformed and
the mechanism inactive, so all call sites wrap as before.

The existing `Thread` constructor wrapping of a worker created by an application `ThreadFactory` is
kept. Work on that thread outside the `lock`/`unlock` scope (`terminated()`, pools with unsupported
queues) keeps the creator's owner, as without the flag.

An occurrence that cannot be identified on a supported pool activates `UNKNOWN`: hits are unattributed
and the first one records a setup ERROR, which makes the fragment incomplete and the CLI join fail. A
failed owner activation falls back to `UNKNOWN` and is counted; any count records a setup ERROR before
the fragment snapshot.

The bridge archive (`stp.qocc.bootstrap.QueueOccurrenceBridge`) is embedded as `bridge.bin`, appended to
the bootstrap search path at startup and read by `java.base`; `java.util.concurrent` is opened to the
agent only to read two private fields: `Executors$DelegatedExecutorService.e` and
`ThreadPoolExecutor.workQueue`.

Test-only properties (prefix `stp.executor.queueOccurrence`): `.preload=true` loads all six classes
before the transformer (retransformation path). `.testSkipHook=<class suffix>` skips one class while
keeping the mechanism active, `.testDropSite=<SimpleClass>#<site>` leaves one hook site out,
`.testForceNoWrap=true` disables call-site wrapping for every receiver and
`.testFailActivation=first|both` makes owner activations fail. They are read only while the feature
flag is on. Setting any of the four `.test*` properties prints one warning line, also without the flag.
