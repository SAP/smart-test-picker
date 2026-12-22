<!-- SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# ASM executor identity decision, 2026-12-22

This is a dated evidence record, not a support contract. Live guidance and unresolved
acceptance criteria are in [ASM context propagation](../asm-context-propagation.md#executor-identity-and-open-work).
[Issue #61](https://github.com/SAP/smart-test-picker/issues/61) was verified open on
2026-12-22; [superclass-dispatch issue #59](https://github.com/SAP/smart-test-picker/issues/59)
was closed. Investigation labels below are not GitHub issue numbers.

## Decision versus integrated implementation

**Final recommendation: DEFER the executor prototypes entirely for 0.3.0.** The
stock-pool candidate preserves references in measured cases, but a rejected second
submission invalidates the first accepted task's coverage. That unambiguous case
previously produced a usable map. The original factory/delegate failures also remain.

**Integration base: `f9aa4abc4e0dce4ea8a2bfd9d9f54a47ae2c98c0`.** It contains the
superclass-dispatch fix and the existing call-site wrappers, not any of these
prototypes. This documentation change adds no code. Relevant implementation:
[call-site transformation](../../stp-agent/src/main/java/com/sap/oss/smarttestpicker/agent/ExecutorCallSiteTransformer.java),
[wrapping entry points](../../stp-runtime/src/main/java/com/sap/oss/smarttestpicker/runtime/RuntimeHooks.java),
[context capture/restoration](../../stp-runtime/src/main/java/com/sap/oss/smarttestpicker/runtime/RuntimeContextService.java).

Deferral does not approve the baseline for unrestricted executor support. Identity-sensitive
applications can behave differently under ASM. Full ordinary execution without the mapping
agent and without map-based reduced selection is the safe workaround for affected applications.
No automatic full-suite fallback or replacement-collector qualification was established.
An enforceable narrower scope or a fix is needed before claiming transparent support.

Local provenance, not prerequisites available in a public clone:

| Revision / label | Meaning |
| --- | --- |
| `010451d2c13991c94d49543f63dc2dc562e8f2b7` | Tests-only executor identity specification on the baseline |
| `480724646aec04044cc280e2bc61ced56c139834` / A | Exact-stock-pool bootstrap worker hooks; sole extraction candidate |
| `fd92e1a3` / B | Delegation/forwarding experiment; not an extraction candidate |
| `768395e713d600e85a9550d29d42b5f3ae45810b` / C | Direct Runnable invocation experiment; not an extraction candidate |

The tests-only and complete experimental histories were preserved locally, not merged.
The reproductions below specify stimuli and expected observations without requiring those commits.
Historical prototype results cannot be rerun byte-for-byte without the matching prototype artifacts;
their local IDs and hashes are provenance, not public download promises.

## Measured outcomes

JVMs: SapMachine **17.0.21.1+2-LTS** and **21.0.13.1+2-LTS**, `-Xverify:all`.
Fresh final checks used one hidden capturing Runnable, exact stock pools, prestarted
workers, bounded latches, live owners A/B and independent direct hits. No FIFO or
total-hit-count inference was used. Both JDKs produced the same results.

| Scenario | Plain / required behavior | Baseline | Candidate A |
| --- | --- | --- | --- |
| Queue R under A; independently run R under B | B owns direct invocation, A queued invocation | Correct edges; queue contains wrapper | Original reference; exact edges; join succeeds |
| Remove queued R; then B directly runs R | remove=true, zero queued executions, no A worker edge | remove=false, one unintended execution under A; join succeeds | remove=true, no queued execution; exact edges; join succeeds |
| Reject B's same R while accepted A is queued | Original rejection/task reference; A runs once with its worker edge | Rejection sees wrapper; exact A edge; join succeeds | Original references/exception; **A worker edge lost**, incomplete, join rejected |
| Same R in two pools, B executes first | One run per pool, exact respective owners | Exact edges, wrapped queue references | Original references and exact edges; join succeeds |
| Same R in two pools, overlap | Two simultaneous runs, exact respective owners | Exact edges, wrapped queue references | Original references and exact edges; join succeeds |
| Same R twice in one pool, later queued slot first | Attribute each accepted submission or reject ambiguity | Wrappers preserve the submission distinction but violate references | Refuses to guess; incomplete; join rejected, unavailable map |

Final measurement: 30 application processes completed, 20 agent fragments decoded,
18 actual CLI joins succeeded. The two A rejection cases (one per JDK) failed join
with `Fragment collection is not completed` and produced no map. Eight of ten A
runs had exact publishable coverage. All baseline runs joined, but its two removal
runs include an edge from unintended execution. Application exit, coverage correctness
and publication availability are separate results.

A marks repeated references ambiguous at execute entry, before admission. Rejection
discards B's record but leaves A marked ambiguous and collection invalidated. Worker
entry then omits A's context. This is a conservative availability regression, not a
silently accepted false-green map. Final registries were empty and worker contexts
restored; cleanup alone did not repair the missing edge.

The original 20 identity checks had 12 pass / 8 fail per JDK on baseline. Candidate A's
later replay had 16 pass / 4 fail; factory/delegate and submit cases remained. Matching
retain, completion, cancellation, execution-before-return and setup controls had equal
baseline/A fragments. Late-event behavior, missing-hook rejection and both actual JDK
load orders were checked. Retained A regression totals were 186 pass / 1 skip on 17
and 187 pass on 21, including runtime and scheduled-super tests, not all eight modules.

### Nonempty coverage is not a safety fallback

A deliberately modified **no-wrapping negative control**, not the baseline, lost
`maven:.::example.SelectionTests#testA -> example.production.WorkerWork#validate(I)I`
while retaining `DirectWork#read()I`. B covered `WorkerWork#other()I`; C covered
`UnrelatedWork#read()I`. Changing only validate from `value + 1` to `value + 2`
selected only B and falsely passed. Full execution failed A: expected 8, got 9.
Baseline and A selected A/B, failed the same A, and excluded C.

Reconstruct with three tests: A calls DirectWork and awaits a prestarted worker's
`validate(7)` result before asserting 8; B calls only other; C only UnrelatedWork.
Use the [native v3 workflow](../native-v3-walkthrough.md) to discover, assign, collect,
join and select against two Git revisions differing only in validate. Assert the
four owner/method pairs above and the actual executed identities. The historical
Maven run used 3.9.15 / Surefire 3.5.6 on JDK21. To study the negative control without
an experimental agent, deliver A's lambda to a prestarted worker through a custom
unrecognized queue API, with no observed executor submission. Treat any accepted
missing A edge as unsafe evidence; this is a reconstruction of the lost-edge mechanism,
not a claim that the current baseline failed the measured stock-pool scenario.
Never delete an edge manually or construct a map to stand in for real collection.

### Forwarding, direct execution and verification

Use a recording factory `F` returning an application wrapper `W` whose run calls R;
pass W to a recording delegate D. Record reference equality at F(R), D(W), the queue
and rejection handler. Never change R or W merely to make an identity assertion pass.
Under A and B separately, give the owner a direct production marker, defer delivery
until a prestarted worker is ready, then execute each retained W once. A's worker-only
method must belong only to A; B's to B; require a usable real joined map. The baseline
and A substitute factory/delegate arguments. B preserved those references but lost
both off-pool worker hits. C recovered both for the controlled ownerless caller.

Competing-owner reconstruction: capture `A -> R -> W`, keep A live, then have B call
the same `invoke(W) { W.run(); }` instruction. In one case this is A's deferred delivery;
in the other it is an independent B invocation before A's delivery. Distinct marker
methods establish the expected owner independently of STP. Required pairs are
`A -> handedOff()V` and `B -> independent()V`; the converse pairs are forbidden.
Repeat A's delivery with an original exception instance, assert the same exception
and B's context restored afterwards. In C the positive handoff return/throw cases
still failed collection. The same task reference, call site and current B context
did not distinguish intent. Rejection is safe but not successful mapping.

For verification-only behavior, have D record W without executing it, then use a
mock verification call. Compare with a second case where D actually delays and runs W.
Do not count captures or mock verification as executed tasks. A supported recording
case must not acquire invented worker edges or become unavailable merely because a
verification call has no matching execution.

## Spring Security focused replay

Subject `a825937b8175ee85872c49d9c7fc25eea8cff991`, JDK21, serial JUnit Platform launcher
over the subject's compiled core test/runtime classpath. This was an exact-identity
replay, not a new whole-project build or PIT campaign. Plain: 58 pass. Baseline/A:
18 pass, 40 fail. B/C: 30 pass, 28 fail, with no publishable combined fragment.
The 36 pending observations in B/C were 12 outer, 12 nested and 12 verification/alias
captures, **not 36 executed tasks**. The baseline fragment was complete with 18 mapped,
40 FAILED and one setup scope; that accounting does not make the changed behavior correct.

Reconstruct the target list using these class/method selectors (fully qualified package
prefix `org.springframework.security.`). Expand Current/Explicit independently:

| Class family | Methods | Count |
| --- | --- | ---: |
| `concurrent.{Current,Explicit}DelegatingSecurityContextScheduledExecutorServiceTests` | execute, submitCallable, submitRunnableWithResult, submitRunnable, scheduleCallable, scheduleRunnable, scheduleWithFixedDelay, scheduleAtFixedRate | 16 |
| `concurrent.{Current,Explicit}DelegatingSecurityContextExecutorServiceTests` | execute, submitCallable, submitRunnableWithResult, submitRunnable | 8 |
| `concurrent.{Current,Explicit}DelegatingSecurityContextExecutorTests` | execute | 2 |
| `task.{Current,Explicit}DelegatingSecurityContextTaskExecutorTests` | execute | 2 |
| `task.{Current,Explicit}DelegatingSecurityContextAsyncTaskExecutorTests` | execute, submit, submitCallable | 6 |
| `scheduling.{Current,Explicit}SecurityContextSchedulingTaskExecutorTests` | execute, submit, submitCallable | 6 |
| `authentication.ReactiveAuthenticationManagerAdapterTests` | authenticateWhenBadCredentialsThenError, authenticateWhenReturnNotAuthenticatedThenError, authenticateWhenSuccessThenSuccess | 3 |
| `authentication.ReactiveUserDetailsServiceAuthenticationManagerTests` | authenticateWhenPasswordEncoderAndFailThenFail, authenticateWhenSuccessThenSuccess, authenticateWhenPasswordNotEqualThenBadCredentials, authenticateWhenUserNotFoundThenBadCredentials, authenticateWhenPasswordEncoderAndSuccessThenSuccess | 5 |
| `authentication.UserDetailsRepositoryReactiveAuthenticationManagerTests` | authenticateWhenPasswordCompromisedThenException, authenticateWhenPasswordServiceAndBadCredentialsThenNotUpdated, authenticateWhenPostAuthenticationChecksFail, authenticateWhenPostAuthenticationChecksNotSet, authenticateWhenAccountExpiredThenException, authenticateWhenPasswordNotCompromisedThenSuccess, authenticateWhenAccountLockedThenException, authenticateWhenAccountDisabledThenException, authenticateWhenPasswordServiceThenUpdated, authenticateWhenPasswordServiceAndUpgradeFalseThenNotUpdated | 10 |

The first six rows contain 12 execute, 20 submit and eight scheduling identity cases.
The last three rows are the 18 focused controls retained after the superclass-dispatch
fix; they are not the separate synthetic scheduling suite. Compile the pinned subject's
core main/tests, resolve its test runtime, select these exact methods using
`DiscoverySelectors.selectMethod`, disable parallel execution and attach the STP JUnit
listener. Use the same classpath/production scope for plain and agent runs; only the
agent attachment changes. Preserve XML/outcomes, exact per-owner edges, setup scopes,
completion and actual CLI join. Rebuilding the subject may change dependency resolution;
record the actual classpath and do not claim a byte-identical historical replay.

The public checkout also retains the independent scheduling dispatch regression:

```sh
./gradlew :stp-agent:test --tests '*ScheduledSuperDispatchTest' --rerun-tasks --no-build-cache
```

Its source is [ScheduledSuperDispatchTest](../../stp-agent/src/test/java/com/sap/oss/smarttestpicker/agent/ScheduledSuperDispatchTest.java).
Historical local test names, useful when reconstructing the acceptance matrix, were
ExecutorIdentityTest, ExecutorBoundaryPocTest and DirectInvocationPocTest. Their local
test commits are not prerequisites for the documented counterexamples.

## Artifact identity and integration cost

SHA-256 identifies the measured artifacts, not every rebuild of the same source:

| Artifact | SHA-256 |
| --- | --- |
| Baseline agent | `dc052dc9f814ca010460d0d610c995f7e61368bfd2fef7c139c33c3af2672f07` |
| Unsafe no-wrapping control | `df66623a82d6d3602bda296d0f86c5a01ae0df86bb56b945a8b116fd687114ab` |
| A agent, used on both JDKs in final probes | `59bc6c570aa03900fe0d88a0a2a23ce90a6897336499a3b6154ce0e920b8b65d` |
| A alternate JDK17 build | `cbdeafe0a566da9d3ad926065324dff99519cb8b3a8c3e5fcf52b1c2b35a255a` |
| B agent | `389ae3e72f461586e3b178d593ece8a84474b8e8c41c9baf517b70da07db0ae1` |
| C agent | `ed0b5ee84ede14e1ac36f3540ecee5bdf7da098a73c4fe58f889c2bcfe89933f` |
| C alternate JDK17 build | `8d73e9701929b73c4524a61d130c2d3a8b69d8c944204eebfc700abe47d5e0ed` |
| Production CLI | `276c3dbae28dc861252d23c0ad2b8fb418196ca3fdfb3205555f54d2283481e4` |

A added bootstrap bridge extraction, JDK retransformation and a java.base read edge,
plus synchronized per-submission state. It intercepts all exact stock pools, not just
the tested prestarted single-worker configuration; inherited methods also cross the
bridge before filtering. Wider rejection policies, disposal paths, agent coexistence,
memory retention and synchronization cost remain unqualified. Missing hooks and genuine
ambiguity reject publication through incomplete-collection diagnostics. Neither that
safeguard nor reference preservation makes supported positive cases disposable.

## Portable stock-pool counterexample

The following two Java sources are complete probe inputs. Save them under
`build/executor-repro/src/production/FinalWork.java` and
`build/executor-repro/src/probe/FinalProbe.java`. They are documentation, not a new
production mechanism or a test-suite change. Modes are `independent`, `remove`,
`reject`, `reverse` and `overlap`; receipts observe baseline defects without stopping
before the fragment is written. Assert against the outcome table above, not exit 0 alone.

Build the current checkout's agent/CLI, compile the sources and compare plain/agent
in separate directories. Repeat with JAVA_HOME set to JDK17 and JDK21. Do not fetch
local prototype commit IDs as if they were public prerequisites.

```sh
./gradlew :stp-agent:agentJar :smart-test-picker-cli:shadowJar
mkdir -p build/executor-repro/classes build/executor-repro/plain build/executor-repro/agent
agent="$PWD/stp-agent/build/libs/stp-agent.jar"
cli=$(find "$PWD/smart-test-picker-cli/build/libs" -maxdepth 1 -name '*-all.jar' -print -quit)
classes="$PWD/build/executor-repro/classes"
"$JAVA_HOME/bin/javac" --release 17 -cp "$agent:$cli" -d "$classes" \
 build/executor-repro/src/production/FinalWork.java build/executor-repro/src/probe/FinalProbe.java
printf '%s\n' "$classes" > build/executor-repro/sources.txt
"$JAVA_HOME/bin/java" -Xverify:all -cp "$classes:$agent:$cli" \
 probe.FinalProbe remove "$PWD/build/executor-repro/plain"
"$JAVA_HOME/bin/java" -Xverify:all \
 "-javaagent:$agent=schemaVersion=3;executionTarget=gradle::test;revision=fixture;shardId=final;runId=final;includes=production.;requireInstrumentation=true;productionSourcesFile=$PWD/build/executor-repro/sources.txt;output=$PWD/build/executor-repro/agent/diagnostic.json;fragmentOutput=$PWD/build/executor-repro/agent/fragment.json" \
 -cp "$classes:$agent:$cli" probe.FinalProbe remove "$PWD/build/executor-repro/agent"
mkdir -p build/executor-repro/agent/pairs
cp build/executor-repro/agent/fragment.json build/executor-repro/agent/pairs/fragment-final.json
cat > build/executor-repro/agent/pairs/tests-final.json <<'JSON'
{"version":1,"revision":"fixture","shardId":"final","tests":["gradle::test::fixture.FinalTests#first","gradle::test::fixture.FinalTests#second"]}
JSON
"$JAVA_HOME/bin/java" -jar "$cli" join-fragments --dir build/executor-repro/agent/pairs \
 --expected-shards 1 --output build/executor-repro/agent/map.json.gz
```

Use fresh directories for each repeat/mode. Compare `observations.json`, fragment and
join result. With prefix `production.FinalWork#` and descriptor `()V`, A always owns
directA, B directB. Independent mode adds A->queuedA and B->independentB. Removal must
add only B->independentB. Rejection adds only A->queuedA. Reverse/overlap add A->queuedA
and B->queuedB. Cross-owner pairs are forbidden. The baseline removal counterexample
publishes the extra A->queuedA because removal failed and the task actually ran.
Both tests stay nonempty, so mandatory empty-test selection cannot hide a missing edge.

For same-pool ambiguity, replace the queue with a latch-controlled deque: accept R
from A and B while the worker is blocked, then return the later queued slot first.
If the mechanism cannot identify that submission, require incomplete collection and
failed join with no map. Do not assume FIFO ownership from repeated object identity.

### production/FinalWork.java

```java
package production;
public final class FinalWork {
    public static void directA() {}
    public static void directB() {}
    public static void queuedA() {}
    public static void queuedB() {}
    public static void independentB() {}
}
```

### probe/FinalProbe.java

```java
package probe;
import java.nio.file.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;
import com.google.gson.GsonBuilder;
import com.sap.oss.smarttestpicker.runtime.*;import com.sap.oss.smarttestpicker.runtime.model.*;import production.FinalWork;
public final class FinalProbe {
 static final RuntimeContextService context=RuntimeContextRegistry.current().orElse(null);
 static void check(boolean value,String why){if(!value)throw new AssertionError(why);}
 static void await(CountDownLatch latch){try{check(latch.await(10,TimeUnit.SECONDS),"bounded latch");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}}
 static TestIdentity begin(String method){var id=new TestIdentity(method,method,"fixture.FinalTests",method,"","fixture","final",context==null?"plain":context.jvmId());if(context!=null)context.beginTest(id);return id;}
 static void end(TestIdentity id){if(context!=null)context.endTest(id,TestResult.successful());}
 static void current(TestIdentity id){check(context==null||context.currentTest().orElseThrow().equals(id),"owner context preserved");}
 public static void main(String[] args)throws Exception {
  String mode=args[0];Path out=Path.of(args[1]);
  System.out.println("LOADED_AGENT="+Class.forName("com.sap.oss.smarttestpicker.agent.StpAgent").getProtectionDomain().getCodeSource().getLocation());
  var workerA=new AtomicReference<Thread>();var workerB=new AtomicReference<Thread>();var rejected=new AtomicReference<Runnable>();
  var rejection=new RejectedExecutionException("original rejection");
  var poolA=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(1),r->{Thread t=new Thread(r,"stock-A");workerA.set(t);return t;},(r,p)->{rejected.set(r);throw rejection;});
  var poolB=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(1),r->{Thread t=new Thread(r,"stock-B");workerB.set(t);return t;});
  poolA.prestartAllCoreThreads();poolB.prestartAllCoreThreads();check(poolA.getClass()==ThreadPoolExecutor.class&&poolB.getClass()==ThreadPoolExecutor.class,"exact stock classes");
  var readyA=new CountDownLatch(1);var releaseA=new CountDownLatch(1);var readyPoolB=new CountDownLatch(1);var releaseB=new CountDownLatch(1);
  poolA.execute(()->{readyA.countDown();await(releaseA);});poolB.execute(()->{readyPoolB.countDown();await(releaseB);});await(readyA);await(readyPoolB);
  var queuedADone=new CountDownLatch(1);var queuedBDone=new CountDownLatch(1);var bothInside=new CountDownLatch(2);
  var aRuns=new AtomicInteger();var bRuns=new AtomicInteger();var directRuns=new AtomicInteger();var active=new AtomicInteger();var peak=new AtomicInteger();
  List<String> order=Collections.synchronizedList(new ArrayList<>());var observations=new ConcurrentHashMap<String,Object>();var error=new AtomicReference<Throwable>();
  Runnable task=()->{
   Thread t=Thread.currentThread();int concurrent=active.incrementAndGet();peak.accumulateAndGet(concurrent,Math::max);
   try{
    if(t==workerA.get()){FinalWork.queuedA();aRuns.incrementAndGet();order.add("queued-A");}
    else if(t==workerB.get()){FinalWork.queuedB();bRuns.incrementAndGet();order.add("queued-B");}
    else {check(t.getName().equals("owner-B"),"known direct executor");FinalWork.independentB();directRuns.incrementAndGet();order.add("direct-B");}
    if(mode.equals("overlap")){bothInside.countDown();await(bothInside);}
   }finally{active.decrementAndGet();if(t==workerA.get())queuedADone.countDown();if(t==workerB.get())queuedBDone.countDown();}
  };
  var bReady=new CountDownLatch(1);var command=new CountDownLatch(1);var commandDone=new CountDownLatch(1);var finishB=new CountDownLatch(1);
  var bThread=new Thread(()->{
   TestIdentity b=begin("second");FinalWork.directB();bReady.countDown();
   try{await(command);
    if(mode.equals("independent")||mode.equals("remove")){task.run();}
    else if(mode.equals("reject")){
     try{poolA.execute(task);throw new AssertionError("expected saturation rejection");}
     catch(RejectedExecutionException ex){observations.put("sameException",ex==rejection);observations.put("rejectedReference",rejected.get()==task);check(ex==rejection,"original rejection preserved");}
    }else{poolB.execute(task);observations.put("queueBReference",poolB.getQueue().peek()==task);}
    current(b);
   }catch(Throwable failure){error.set(failure);}finally{commandDone.countDown();await(finishB);end(b);}
  },"owner-B");bThread.start();await(bReady);
  TestIdentity a=begin("first");FinalWork.directA();boolean removed=false;
  try{
   poolA.execute(task);observations.put("queueAReference",poolA.getQueue().peek()==task);observations.put("hiddenTask",task.getClass().isHidden());
   if(mode.equals("remove")){removed=poolA.remove(task);observations.put("removed",removed);}
   command.countDown();await(commandDone);if(error.get()!=null)throw new AssertionError(error.get());
   if(mode.equals("reverse")){releaseB.countDown();await(queuedBDone);releaseA.countDown();await(queuedADone);check(order.equals(List.of("queued-B","queued-A")),"reverse completion");}
   else if(mode.equals("overlap")){releaseA.countDown();releaseB.countDown();await(queuedADone);await(queuedBDone);check(peak.get()==2,"real overlapping execution");}
   else{releaseA.countDown();if(!removed)await(queuedADone);}
   current(a);
  }finally{releaseA.countDown();releaseB.countDown();finishB.countDown();bThread.join(15000);check(!bThread.isAlive(),"B finished");end(a);}
  poolA.submit(()->check(context==null||context.currentTest().isEmpty(),"A worker cleaned")).get(10,TimeUnit.SECONDS);
  poolB.submit(()->check(context==null||context.currentTest().isEmpty(),"B worker cleaned")).get(10,TimeUnit.SECONDS);
  poolA.shutdown();poolB.shutdown();check(poolA.awaitTermination(10,TimeUnit.SECONDS)&&poolB.awaitTermination(10,TimeUnit.SECONDS),"pools finished");
  observations.put("scenario",mode);observations.put("aRuns",aRuns.get());observations.put("bRuns",bRuns.get());observations.put("directRuns",directRuns.get());observations.put("peak",peak.get());observations.put("order",order);observations.put("contextClean",true);
  Files.writeString(out.resolve("observations.json"),new GsonBuilder().setPrettyPrinting().create().toJson(observations));System.out.println(new GsonBuilder().create().toJson(observations));
 }
}
```
