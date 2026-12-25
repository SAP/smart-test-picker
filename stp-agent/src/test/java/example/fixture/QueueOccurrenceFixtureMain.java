// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.fixture;

import com.sap.oss.smarttestpicker.runtime.RuntimeContextRegistry;
import com.sap.oss.smarttestpicker.runtime.RuntimeContextService;
import com.sap.oss.smarttestpicker.runtime.model.TestIdentity;
import com.sap.oss.smarttestpicker.runtime.model.TestResult;
import example.instrumented.QueueOccurrenceWork;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Queue occurrence histories on stock JDK pools. Behaviour facts must be identical with and without
 * the agent; ownership is asserted by the test from the real fragment. Usage: case outputDirectory.
 */
public final class QueueOccurrenceFixtureMain {
	static final RuntimeContextService CONTEXT = RuntimeContextRegistry.current().orElse(null);
	static final List<String> FACTS = Collections.synchronizedList(new ArrayList<>());
	static final AtomicBoolean WRAPPED = new AtomicBoolean();

	private QueueOccurrenceFixtureMain() {
	}

	public static void main(String[] args) throws Exception {
		String scenario = args[0];
		Path out = Path.of(args[1]);
		System.out.println("LOADED_AGENT=" + (CONTEXT == null ? "none" : Class.forName(
				"com.sap.oss.smarttestpicker.agent.StpAgent").getProtectionDomain().getCodeSource().getLocation()));
		switch (scenario) {
			case "reject-before" -> reject(Timing.BEFORE);
			case "reject-during" -> reject(Timing.DURING);
			case "reject-after" -> reject(Timing.AFTER);
			case "same-accepted" -> sameAccepted();
			case "later-first" -> laterFirst();
			case "replace-after" -> replace(false);
			case "replace-handler" -> replace(true);
			case "remove-first-abq" -> removeFirst(new ArrayBlockingQueue<>(4));
			case "remove-first-lbq" -> removeFirst(new LinkedBlockingQueue<>());
			case "interior-remove-abq" -> interior(new ArrayBlockingQueue<>(4), false);
			case "interior-remove-lbq" -> interior(new LinkedBlockingQueue<>(), false);
			case "bulk-remove-abq" -> interior(new ArrayBlockingQueue<>(4), true);
			case "bulk-remove-lbq" -> interior(new LinkedBlockingQueue<>(), true);
			case "submit" -> submit();
			case "submit-cancel" -> submitCancel();
			case "futuretask-by-a" -> futureTaskByA();
			case "schedule-once" -> scheduleOnce();
			case "schedule-periodic" -> schedulePeriodic();
			case "cached-reuse" -> cachedReuse();
			case "queue-subclass" -> queueSubclass();
			case "before-execute-polls" -> beforeExecutePolls();
			case "single-thread" -> singleThread();
			case "single-thread-scheduled" -> singleThreadScheduled();
			case "unconfigurable-forkjoin" -> unconfigurable(Executors.unconfigurableExecutorService(new ForkJoinPool(1)));
			case "unconfigurable-application" -> unconfigurable(Executors.unconfigurableExecutorService(new ThreadPerTask()));
			case "release-abq" -> releases(pool(new ArrayBlockingQueue<>(8)));
			case "release-lbq" -> releases(pool(new LinkedBlockingQueue<>()));
			case "release-scheduled" -> releases(scheduled());
			case "consumer-releases" -> consumerReleases();
			case "no-application-calls" -> noApplicationCalls();
			case "invoke-and-reflection" -> invokeAndReflection();
			case "completable-then-apply" -> completableThenApply();
			case "mixed-abq" -> mixedArrayQueue();
			case "super-schedule" -> superSchedule();
			case "hook-throws-before" -> hookThrows(Hook.BEFORE);
			case "hook-throws-task" -> hookThrows(Hook.TASK);
			case "hook-throws-after" -> hookThrows(Hook.AFTER);
			case "terminated-by-a" -> terminatedByA();
			case "priority-before-execute-by-a" -> priorityBeforeExecuteByA();
			case "dropped-site-abq-bulk", "dropped-site-sq-poll" -> sameAccepted();
			case "activation-failure-plain-first", "activation-failure-plain-both" -> activationFailure(false);
			case "activation-failure-runnable-first", "activation-failure-runnable-both" -> activationFailure(true);
			case "unsupported-priority" -> unsupportedPriority();
			case "unknown-occurrence" -> unknownOccurrence();
			case "stress" -> stress(out);
			default -> throw new IllegalArgumentException(scenario);
		}
		List<String> facts = new ArrayList<>(FACTS);
		Collections.sort(facts);
		Files.write(out.resolve("behavior.txt"), facts);
		Files.writeString(out.resolve("wrapping.txt"), "wrapped=" + WRAPPED.get() + "\n");
	}

	// ---- shared helpers -------------------------------------------------------------------

	static void fact(String key, Object value) {
		FACTS.add(key + "=" + value);
	}

	static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	static void await(CountDownLatch latch) {
		try {
			check(latch.await(15, TimeUnit.SECONDS), "bounded wait");
		} catch (InterruptedException failure) {
			throw new AssertionError(failure);
		}
	}

	/**
	 * True only when an STP wrapper sits directly around the task, before the first JDK execution frame.
	 * A wrapper further down (around a whole worker thread created by an owner) does not replace the
	 * task reference and is not task wrapping.
	 */
	static boolean wrapped() {
		return StackWalker.getInstance().walk(frames -> {
			for (var iterator = frames.iterator(); iterator.hasNext();) {
				String type = iterator.next().getClassName();
				if (type.equals("com.sap.oss.smarttestpicker.runtime.RuntimeContextService")) return true;
				if (type.startsWith("java.util.concurrent.") || type.startsWith("stp.qocc.bootstrap.")
						|| type.equals("java.lang.Thread")) return false;
			}
			return false;
		});
	}

	/** The shared, capturing task. The same instance is submitted by several owners. */
	static Runnable shared(AtomicInteger runs, CountDownLatch done) {
		return () -> {
			if (wrapped()) WRAPPED.set(true);
			runs.incrementAndGet();
			QueueOccurrenceWork.worker();
			done.countDown();
		};
	}

	static ThreadFactory named() {
		return task -> new Thread(task, "worker");
	}

	static ThreadPoolExecutor pool(BlockingQueue<Runnable> queue) {
		return pool(queue, new ThreadPoolExecutor.AbortPolicy());
	}

	static ThreadPoolExecutor pool(BlockingQueue<Runnable> queue, RejectedExecutionHandler handler) {
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, queue, named(), handler);
		check(pool.prestartAllCoreThreads() == 1, "prestarted single worker");
		return pool;
	}

	static ScheduledThreadPoolExecutor scheduled() {
		ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1, named());
		pool.prestartAllCoreThreads();
		return pool;
	}

	/** Occupies the single worker from the owner-free main thread. */
	static final class Hold {
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		final Runnable task = () -> {
			started.countDown();
			await(release);
		};

		static Hold on(ExecutorService pool) {
			Hold hold = new Hold();
			pool.execute(hold.task);
			await(hold.started);
			return hold;
		}
	}

	static void finish(ExecutorService pool) throws Exception {
		Callable<Boolean> check = () -> CONTEXT == null || CONTEXT.currentTest().isEmpty();
		Future<Boolean> clean = null;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
		while (clean == null) {
			try {
				clean = pool.submit(check);
			} catch (RejectedExecutionException busy) {
				// A bounded pool whose only worker has not yet returned to its queue (cached reuse).
				check(System.nanoTime() < deadline, "worker returned to its queue");
				Thread.onSpinWait();
			}
		}
		fact("workerReuseClean", clean.get(15, TimeUnit.SECONDS));
		pool.shutdown();
		check(pool.awaitTermination(15, TimeUnit.SECONDS), "terminated");
	}

	static TestIdentity begin(String name) {
		TestIdentity identity = new TestIdentity(name, name, "fixture.QueueTests", name, "", "fixture", "queue",
				CONTEXT == null ? "plain" : CONTEXT.jvmId());
		if (CONTEXT != null) CONTEXT.beginTest(identity);
		return identity;
	}

	/** A live test owner on its own thread. Actions run synchronously or asynchronously on it. */
	static final class Owner implements AutoCloseable {
		final Thread thread;
		private Callable<?> pending;
		private Object result;
		private Throwable failure;
		private boolean busy;
		private boolean closed;
		private final CountDownLatch began = new CountDownLatch(1);

		Owner(String name, Runnable direct) {
			thread = new Thread(() -> loop(name, direct), "owner-" + name);
			thread.start();
			await(began);
		}

		private void loop(String name, Runnable direct) {
			TestIdentity identity = begin(name);
			try {
				if (direct != null) direct.run();
				began.countDown();
				while (true) {
					Callable<?> action;
					synchronized (this) {
						while (pending == null && !closed) wait();
						if (pending == null) break;
						action = pending;
					}
					Object value = null;
					Throwable thrown = null;
					try {
						value = action.call();
					} catch (Throwable problem) {
						thrown = problem;
					}
					synchronized (this) {
						pending = null;
						result = value;
						failure = thrown;
						busy = false;
						notifyAll();
					}
				}
			} catch (InterruptedException interrupted) {
				throw new AssertionError(interrupted);
			} finally {
				if (CONTEXT != null) {
					check(CONTEXT.currentTest().orElseThrow().equals(identity), "owner context restored");
					CONTEXT.endTest(identity, TestResult.successful());
				}
			}
		}

		synchronized void async(Callable<?> action) {
			check(!busy, "owner idle");
			busy = true;
			pending = action;
			notifyAll();
		}

		synchronized Object join() throws Exception {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (busy) {
				long left = deadline - System.nanoTime();
				check(left > 0, "owner action bounded");
				TimeUnit.NANOSECONDS.timedWait(this, left);
			}
			if (failure instanceof Exception exception) throw exception;
			if (failure instanceof Error error) throw error;
			return result;
		}

		Object call(Callable<?> action) throws Exception {
			async(action);
			return join();
		}

		void run(Runnable action) throws Exception {
			call(() -> {
				action.run();
				return null;
			});
		}

		@Override
		public void close() throws Exception {
			synchronized (this) {
				closed = true;
				notifyAll();
			}
			thread.join(15000);
			check(!thread.isAlive(), "owner finished");
		}
	}

	static Owner a() {
		return new Owner("A", QueueOccurrenceWork::directA);
	}

	static Owner b() {
		return new Owner("B", QueueOccurrenceWork::directB);
	}

	// ---- rejection ------------------------------------------------------------------------

	enum Timing { BEFORE, DURING, AFTER }

	static void reject(Timing timing) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		RejectedExecutionException failure = new RejectedExecutionException("original B rejection");
		AtomicReference<Runnable> rejected = new AtomicReference<>();
		AtomicReference<Thread> holding = new AtomicReference<>();
		Hold[] hold = new Hold[1];
		ArrayBlockingQueue<Runnable> queue = timing != Timing.BEFORE ? new ArrayBlockingQueue<>(1)
				: new ArrayBlockingQueue<>(1) {
					@Override
					public boolean offer(Runnable task) {
						boolean accepted = super.offer(task);
						if (Thread.currentThread() == holding.get()) {
							hold[0].release.countDown();
							await(done);
						}
						return accepted;
					}
				};
		ThreadPoolExecutor pool = pool(queue, (task, executor) -> {
			rejected.set(task);
			if (timing == Timing.DURING) {
				hold[0].release.countDown();
				await(done);
			}
			throw failure;
		});
		hold[0] = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			fact("queuedOriginal", queue.peek() == r);
			Object caught = b.call(() -> {
				holding.set(Thread.currentThread());
				try {
					pool.execute(r);
					return "accepted";
				} catch (RejectedExecutionException exception) {
					return exception == failure ? "original" : "other";
				}
			});
			fact("rejection", caught);
			fact("handlerSawOriginal", rejected.get() == r);
			fact("ranBeforeReturn", runs.get());
			hold[0].release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	// ---- repeated accepted submissions -----------------------------------------------------

	static void sameAccepted() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
		ThreadPoolExecutor pool = pool(queue);
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			b.run(() -> pool.execute(r));
			fact("bothQueuedOriginal", queue.stream().allMatch(task -> task == r) && queue.size() == 2);
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** B's later submission runs first, as a new worker's first task, while A's entry waits. */
	static void laterFirst() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch first = new CountDownLatch(1);
		CountDownLatch gate = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = () -> {
			if (wrapped()) WRAPPED.set(true);
			int run = runs.incrementAndGet();
			QueueOccurrenceWork.worker();
			first.countDown();
			// The second worker must not take A's entry before the queue is inspected.
			if (run == 1) await(gate);
			done.countDown();
		};
		ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(1);
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 2, 60, TimeUnit.SECONDS, queue, named());
		check(pool.prestartCoreThread(), "first worker");
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			b.run(() -> pool.execute(r));
			await(first);
			fact("laterRanFirstWhileEarlierQueued", queue.peek() == r && runs.get() == 1);
			gate.countDown();
			hold.release.countDown();
			await(done);
			fact("largestPoolSize", pool.getLargestPoolSize());
			finish(pool);
			fact("runs", runs.get());
		}
	}

	// ---- replacement after rejection ------------------------------------------------------

	static void replace(boolean insideHandler) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		RejectedExecutionException failure = new RejectedExecutionException("original B rejection");
		ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(1);
		ThreadPoolExecutor pool = pool(queue, (task, executor) -> {
			if (insideHandler) {
				fact("handlerPolledOriginal", queue.poll() == r && queue.isEmpty());
				fact("handlerOffered", queue.offer(r));
			}
			throw failure;
		});
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			b.run(() -> {
				try {
					pool.execute(r);
					fact("rejection", "missing");
				} catch (RejectedExecutionException exception) {
					fact("rejection", exception == failure);
				}
				if (!insideHandler) {
					fact("polledOriginal", queue.poll() == r && queue.isEmpty());
					fact("offered", queue.offer(r));
				}
			});
			fact("queuedOriginal", queue.peek() == r && queue.size() == 1);
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	// ---- removal --------------------------------------------------------------------------

	static void removeFirst(BlockingQueue<Runnable> queue) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ThreadPoolExecutor pool = pool(queue);
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			b.run(() -> pool.execute(r));
			fact("removedByA", a.call(() -> pool.remove(r)));
			fact("remainingOriginal", queue.size() == 1 && queue.peek() == r);
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** Entries R(A), Q1, R(B) [, Q2]: interior or bulk removal must keep both R owners. */
	static void interior(BlockingQueue<Runnable> queue, boolean bulk) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		Runnable q1 = QueueOccurrenceWork::removed;
		Runnable q2 = QueueOccurrenceWork::removed;
		ThreadPoolExecutor pool = pool(queue);
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			pool.execute(q1);
			b.run(() -> pool.execute(r));
			if (bulk) {
				pool.execute(q2);
				fact("bulkRemoved", queue.removeIf(task -> task == q1 || task == q2));
			} else {
				fact("interiorRemoved", queue.remove(q1));
			}
			fact("remainingOriginal", queue.size() == 2 && queue.stream().allMatch(task -> task == r));
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	// ---- submit ---------------------------------------------------------------------------

	static final class RecordingPool extends ThreadPoolExecutor {
		final List<Object> arguments = Collections.synchronizedList(new ArrayList<>());

		RecordingPool() {
			super(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), named());
			prestartAllCoreThreads();
		}

		@Override
		protected <T> RunnableFuture<T> newTaskFor(Runnable task, T value) {
			arguments.add(task);
			return super.newTaskFor(task, value);
		}

		@Override
		protected <T> RunnableFuture<T> newTaskFor(Callable<T> task) {
			arguments.add(task);
			return super.newTaskFor(task);
		}
	}

	static void submit() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		Object value = new Object();
		IllegalStateException boom = new IllegalStateException("boom");
		Callable<String> callable = () -> {
			if (wrapped()) WRAPPED.set(true);
			return QueueOccurrenceWork.call();
		};
		Callable<String> failing = () -> {
			if (wrapped()) WRAPPED.set(true);
			QueueOccurrenceWork.fail();
			throw boom;
		};
		RecordingPool pool = new RecordingPool();
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			Future<?> f1 = (Future<?>) a.call(() -> pool.submit(r));
			Future<?> f2 = (Future<?>) b.call(() -> pool.submit(r, value));
			Future<?> f3 = (Future<?>) a.call(() -> pool.submit(callable));
			Future<?> f4 = (Future<?>) b.call(() -> pool.submit(failing));
			fact("newTaskForOriginal", pool.arguments.equals(List.of(r, r, callable, failing))
					&& pool.arguments.get(0) == r && pool.arguments.get(2) == callable && pool.arguments.get(3) == failing);
			hold.release.countDown();
			fact("runnableResult", f1.get(15, TimeUnit.SECONDS) == null);
			fact("runnableValue", f2.get(15, TimeUnit.SECONDS) == value);
			fact("callableResult", f3.get(15, TimeUnit.SECONDS));
			try {
				f4.get(15, TimeUnit.SECONDS);
				fact("failure", "missing");
			} catch (ExecutionException exception) {
				fact("failureCause", exception.getCause() == boom);
			}
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	static void submitCancel() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		Runnable r = shared(runs, new CountDownLatch(1));
		ThreadPoolExecutor pool = pool(new LinkedBlockingQueue<>());
		Hold hold = Hold.on(pool);
		try (Owner a = a()) {
			Future<?> future = (Future<?>) a.call(() -> pool.submit(r));
			fact("cancelled", a.call(() -> future.cancel(false)));
			hold.release.countDown();
			finish(pool);
			fact("isCancelled", future.isCancelled());
			fact("runs", runs.get());
		}
	}

	/** A constructs the FutureTask; B executes it on the pool. B owns the execution. */
	static void futureTaskByA() throws Exception {
		Callable<String> callable = () -> {
			if (wrapped()) WRAPPED.set(true);
			return QueueOccurrenceWork.call();
		};
		ThreadPoolExecutor pool = pool(new LinkedBlockingQueue<>());
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			@SuppressWarnings("unchecked")
			FutureTask<String> task = (FutureTask<String>) a.call(() -> new FutureTask<>(callable));
			b.run(() -> pool.execute(task));
			fact("queuedOriginal", pool.getQueue().peek() == task);
			hold.release.countDown();
			fact("result", task.get(15, TimeUnit.SECONDS));
			finish(pool);
		}
	}

	// ---- scheduling -----------------------------------------------------------------------

	static void scheduleOnce() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		ScheduledThreadPoolExecutor pool = scheduled();
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.schedule(r, 300, TimeUnit.MILLISECONDS));
			b.run(() -> pool.schedule(r, 0, TimeUnit.MILLISECONDS));
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	static void schedulePeriodic() throws Exception {
		AtomicInteger periodicRuns = new AtomicInteger();
		CountDownLatch three = new CountDownLatch(3);
		Runnable periodic = () -> {
			if (wrapped()) WRAPPED.set(true);
			periodicRuns.incrementAndGet();
			QueueOccurrenceWork.worker();
			three.countDown();
		};
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch once = new CountDownLatch(1);
		Runnable r = () -> {
			if (wrapped()) WRAPPED.set(true);
			runs.incrementAndGet();
			QueueOccurrenceWork.call();
			once.countDown();
		};
		ScheduledThreadPoolExecutor pool = scheduled();
		try (Owner a = a(); Owner b = b()) {
			ScheduledFuture<?> future = (ScheduledFuture<?>) a.call(
					() -> pool.scheduleAtFixedRate(periodic, 0, 5, TimeUnit.MILLISECONDS));
			await(three);
			b.run(() -> pool.schedule(r, 0, TimeUnit.MILLISECONDS));
			await(once);
			fact("periodicCancelled", a.call(() -> future.cancel(false)));
			finish(pool);
			fact("periodicAtLeastThree", periodicRuns.get() >= 3);
			fact("runs", runs.get());
		}
	}

	// ---- worker reuse, subclasses, delegates -----------------------------------------------

	static void cachedReuse() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch first = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = () -> {
			if (wrapped()) WRAPPED.set(true);
			runs.incrementAndGet();
			QueueOccurrenceWork.worker();
			first.countDown();
			done.countDown();
		};
		ThreadPoolExecutor pool = new ThreadPoolExecutor(0, 1, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), named());
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			await(first);
			fact("handoffAccepted", b.call(() -> {
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (System.nanoTime() < deadline) {
					try {
						pool.execute(r);
						return true;
					} catch (RejectedExecutionException idleWorkerNotYetPolling) {
						Thread.onSpinWait();
					}
				}
				return false;
			}));
			await(done);
			fact("largestPoolSize", pool.getLargestPoolSize());
			finish(pool);
			fact("runs", runs.get());
		}
	}

	static void queueSubclass() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		AtomicInteger offers = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>() {
			@Override
			public boolean offer(Runnable task) {
				offers.incrementAndGet();
				return super.offer(task);
			}
		};
		ThreadPoolExecutor pool = pool(queue);
		Hold hold = Hold.on(pool);
		try (Owner a = a()) {
			a.run(() -> pool.execute(r));
			fact("queuedOriginal", queue.peek() == r);
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("offers", offers.get());
			fact("runs", runs.get());
		}
	}

	/** beforeExecute dequeues from another hooked queue after the pool bound its own entry. */
	static void beforeExecutePolls() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ArrayBlockingQueue<Runnable> side = new ArrayBlockingQueue<>(1);
		Runnable sideTask = QueueOccurrenceWork::removed;
		AtomicReference<Object> polled = new AtomicReference<>();
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), named()) {
			@Override
			protected void beforeExecute(Thread thread, Runnable task) {
				Runnable taken = side.poll();
				if (taken != null) polled.set(taken);
			}
		};
		pool.prestartAllCoreThreads();
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			b.run(() -> fact("sideOffered", side.offer(sideTask)));
			a.run(() -> pool.execute(r));
			hold.release.countDown();
			await(done);
			fact("sidePolledByBeforeExecute", polled.get() == sideTask);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	static void singleThread() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		ExecutorService pool = Executors.newSingleThreadExecutor(named());
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			Future<?> future = (Future<?>) b.call(() -> pool.submit(r));
			hold.release.countDown();
			fact("submitResult", future.get(15, TimeUnit.SECONDS) == null);
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	static void singleThreadScheduled() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor(named());
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.schedule(r, 200, TimeUnit.MILLISECONDS));
			b.run(() -> pool.execute(r));
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** An application ExecutorService that starts one thread per task. */
	static final class ThreadPerTask extends AbstractExecutorService {
		private volatile boolean shutdown;

		@Override
		public void execute(Runnable command) {
			new Thread(command, "application-thread").start();
		}

		@Override
		public void shutdown() {
			shutdown = true;
		}

		@Override
		public List<Runnable> shutdownNow() {
			shutdown = true;
			return List.of();
		}

		@Override
		public boolean isShutdown() {
			return shutdown;
		}

		@Override
		public boolean isTerminated() {
			return shutdown;
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) {
			return true;
		}
	}

	static void unconfigurable(ExecutorService pool) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		try (Owner a = a()) {
			a.run(() -> pool.execute(r));
			await(done);
			pool.shutdown();
			check(pool.awaitTermination(15, TimeUnit.SECONDS), "terminated");
			fact("runs", runs.get());
		}
	}

	static void unsupportedPriority() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ThreadPoolExecutor pool = pool(new PriorityBlockingQueue<>(4,
				(left, right) -> Integer.compare(System.identityHashCode(left), System.identityHashCode(right))));
		Hold hold = Hold.on(pool);
		try (Owner a = a()) {
			a.run(() -> pool.execute(r));
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** Negative control: run by the test with one queue hook skipped and call-site wrapping forced off. */
	static void unknownOccurrence() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ThreadPoolExecutor pool = pool(new LinkedBlockingQueue<>());
		Hold hold = Hold.on(pool);
		try (Owner a = a()) {
			a.run(() -> pool.execute(r));
			hold.release.countDown();
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	// ---- references after removal ----------------------------------------------------------

	static final class Removable implements Runnable {
		@Override
		public void run() {
			QueueOccurrenceWork.removed();
		}
	}

	/** clear, drainTo and removeIf must leave no reachable reference to the removed tasks. */
	static void releases(ThreadPoolExecutor pool) throws Exception {
		Hold hold = pool instanceof ScheduledThreadPoolExecutor ? null : Hold.on(pool);
		BlockingQueue<Runnable> queue = pool.getQueue();
		List<WeakReference<Object>> references = Collections.synchronizedList(new ArrayList<>());
		Consumer<Integer> fill = count -> {
			for (int i = 0; i < count; i++) {
				Removable task = new Removable();
				references.add(new WeakReference<>(task));
				if (pool instanceof ScheduledThreadPoolExecutor scheduled) scheduled.schedule(task, 1, TimeUnit.HOURS);
				else pool.execute(task);
			}
		};
		try (Owner a = a()) {
			a.run(() -> fill.accept(3));
			queue.clear();
			a.run(() -> fill.accept(2));
			List<Runnable> drained = new ArrayList<>();
			fact("drained", queue.drainTo(drained));
			drained.clear();
			a.run(() -> fill.accept(2));
			fact("removedIf", queue.removeIf(task -> true));
			fact("empty", queue.isEmpty());
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			boolean collected = false;
			while (!collected && System.nanoTime() < deadline) {
				System.gc();
				collected = references.stream().allMatch(reference -> reference.get() == null);
				if (!collected) Thread.sleep(20);
			}
			fact("removedTasksCollected", collected);
			if (hold != null) hold.release.countDown();
			finish(pool);
		}
	}

	/**
	 * The worker is created under A by an application ThreadFactory, B's task runs on it. The test injects
	 * a failing activation; the old thread context must never silently own B's work.
	 */
	static void activationFailure(boolean runnableFactory) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ThreadFactory factory = runnableFactory ? task -> new Thread(() -> task.run(), "worker") : named();
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> check(pool.prestartCoreThread(), "worker created under A"));
			b.run(() -> pool.execute(r));
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** invokeAll, invokeAny and reflective execute have no call-site wrapping on main. */
	static void invokeAndReflection() throws Exception {
		Callable<String> callable = () -> {
			if (wrapped()) WRAPPED.set(true);
			QueueOccurrenceWork.worker();
			return "done";
		};
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		ThreadPoolExecutor pool = pool(new LinkedBlockingQueue<>());
		try (Owner a = a(); Owner b = b()) {
			fact("invokeAll", a.call(() -> pool.invokeAll(List.of(callable, callable)).size()));
			fact("invokeAny", b.call(() -> pool.invokeAny(List.of(callable))));
			b.run(() -> {
				try {
					ThreadPoolExecutor.class.getMethod("execute", Runnable.class).invoke(pool, r);
				} catch (ReflectiveOperationException failure) {
					throw new AssertionError(failure);
				}
			});
			await(done);
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** A registers the stage; B completes the source, so the pool receives the task from B's thread. */
	static void completableThenApply() throws Exception {
		ThreadPoolExecutor pool = pool(new LinkedBlockingQueue<>());
		CompletableFuture<String> source = new CompletableFuture<>();
		try (Owner a = a(); Owner b = b()) {
			@SuppressWarnings("unchecked")
			CompletableFuture<String> dependent = (CompletableFuture<String>) a.call(() -> source.thenApplyAsync(value -> {
				if (wrapped()) WRAPPED.set(true);
				QueueOccurrenceWork.worker();
				return value + "!";
			}, pool));
			b.run(() -> source.complete("value"));
			fact("result", dependent.get(15, TimeUnit.SECONDS));
			finish(pool);
		}
	}

	static final class Marked implements Runnable {
		final CountDownLatch done;

		Marked(CountDownLatch done) {
			this.done = done;
		}

		@Override
		public void run() {
			QueueOccurrenceWork.worker();
			done.countDown();
		}
	}

	/** Runnables and plain data in one ArrayBlockingQueue, with interior and bulk removal of the data. */
	@SuppressWarnings({"unchecked", "rawtypes"})
	static void mixedArrayQueue() throws Exception {
		CountDownLatch done = new CountDownLatch(2);
		ArrayBlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(6);
		Queue<Object> raw = (Queue) queue;
		List<WeakReference<Object>> references = Collections.synchronizedList(new ArrayList<>());
		ThreadPoolExecutor pool = pool(queue);
		Hold hold = Hold.on(pool);
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> {
				Marked task = new Marked(done);
				references.add(new WeakReference<>(task));
				pool.execute(task);
			});
			check(raw.offer("data-1"), "data-1 queued");
			b.run(() -> {
				Marked task = new Marked(done);
				references.add(new WeakReference<>(task));
				pool.execute(task);
			});
			check(raw.offer("data-2"), "data-2 queued");
			check(raw.offer("data-3"), "data-3 queued");
			fact("interiorDataRemoved", raw.remove("data-1"));
			fact("bulkDataRemoved", raw.removeIf(element -> element instanceof String));
			fact("remaining", queue.size());
			hold.release.countDown();
			await(done);
			finish(pool);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			boolean collected = false;
			while (!collected && System.nanoTime() < deadline) {
				System.gc();
				collected = references.stream().allMatch(reference -> reference.get() == null);
				if (!collected) Thread.sleep(20);
			}
			fact("executedTasksCollected", collected);
		}
	}

	/** A ScheduledThreadPoolExecutor subclass whose schedule override calls super.schedule. */
	static final class RecordingScheduled extends ScheduledThreadPoolExecutor {
		final List<Object> scheduled = Collections.synchronizedList(new ArrayList<>());
		final List<Object> decorated = Collections.synchronizedList(new ArrayList<>());

		RecordingScheduled() {
			super(1, named());
			prestartAllCoreThreads();
		}

		@Override
		public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
			scheduled.add(command);
			return super.schedule(command, delay, unit);
		}

		@Override
		protected <V> RunnableScheduledFuture<V> decorateTask(Runnable runnable, RunnableScheduledFuture<V> task) {
			decorated.add(runnable);
			return task;
		}
	}

	static void superSchedule() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		RecordingScheduled pool = new RecordingScheduled();
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.schedule(r, 0, TimeUnit.MILLISECONDS));
			b.run(() -> pool.schedule(r, 0, TimeUnit.MILLISECONDS));
			await(done);
			fact("scheduleOverrideSawOriginal", pool.scheduled.size() == 2 && pool.scheduled.stream().allMatch(task -> task == r));
			fact("decorateTaskSawOriginal", pool.decorated.size() == 2 && pool.decorated.stream().allMatch(task -> task == r));
			finish(pool);
			fact("runs", runs.get());
		}
	}

	enum Hook { BEFORE, TASK, AFTER }

	/** A pool whose beforeExecute and afterExecute call production code, and can throw for one task. */
	static class HookPool extends ThreadPoolExecutor {
		final Hook throwing;
		volatile Runnable bad;

		HookPool(BlockingQueue<Runnable> queue, Hook throwing) {
			super(1, 1, 0, TimeUnit.SECONDS, queue, named());
			this.throwing = throwing;
		}

		@Override
		protected void beforeExecute(Thread thread, Runnable task) {
			QueueOccurrenceWork.before();
			if (throwing == Hook.BEFORE && task == bad) throw new IllegalStateException("beforeExecute");
		}

		@Override
		protected void afterExecute(Runnable task, Throwable thrown) {
			QueueOccurrenceWork.after();
			if (throwing == Hook.AFTER && task == bad) throw new IllegalStateException("afterExecute");
		}
	}

	/**
	 * The worker is created under A by an application ThreadFactory with A's failing task as its first
	 * task. Its replacement then runs B's task and an ownerless task. The owner must cover beforeExecute,
	 * the task and afterExecute, and an ownerless task must not inherit the creator.
	 */
	static void hookThrows(Hook hook) throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		Runnable ownerless = () -> {
			QueueOccurrenceWork.removed();
			done.countDown();
		};
		HookPool pool = new HookPool(new LinkedBlockingQueue<>(), hook);
		Runnable bad = () -> {
			QueueOccurrenceWork.fail();
			if (hook == Hook.TASK) throw new IllegalStateException("task");
		};
		pool.bad = bad;
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(bad));
			b.run(() -> pool.execute(r));
			pool.execute(ownerless);
			await(done);
			fact("completedTasks", pool.getCompletedTaskCount() >= 2);
			pool.shutdown();
			check(pool.awaitTermination(15, TimeUnit.SECONDS), "terminated");
			fact("runs", runs.get());
		}
	}

	/** terminated() runs on the last exiting worker, created by A: it stays with A, as on main. */
	static void terminatedByA() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		Runnable r = shared(runs, done);
		try (Owner a = a()) {
			fact("terminated", a.call(() -> {
				ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), named()) {
					@Override
					protected void terminated() {
						QueueOccurrenceWork.terminated();
					}
				};
				pool.execute(r);
				await(done);
				pool.shutdown();
				return pool.awaitTermination(15, TimeUnit.SECONDS);
			}));
			fact("runs", runs.get());
		}
	}

	/** An unsupported queue: beforeExecute of A's second task stays with A, as on main. */
	static void priorityBeforeExecuteByA() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		CountDownLatch release = new CountDownLatch(1);
		Runnable first = () -> {
			if (wrapped()) WRAPPED.set(true);
			await(release);
			runs.incrementAndGet();
			QueueOccurrenceWork.worker();
			done.countDown();
		};
		Runnable second = shared(runs, done);
		try (Owner a = a()) {
			fact("terminated", a.call(() -> {
				HookPool pool = new HookPool(new PriorityBlockingQueue<>(4,
						(left, right) -> Integer.compare(System.identityHashCode(left), System.identityHashCode(right))), null);
				pool.execute(first);
				pool.execute(second);
				release.countDown();
				await(done);
				pool.shutdown();
				return pool.awaitTermination(15, TimeUnit.SECONDS);
			}));
			fact("runs", runs.get());
		}
	}

	/** The agent must not call overridable pool methods such as getQueue() on a submission. */
	static void noApplicationCalls() throws Exception {
		AtomicInteger runs = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(2);
		Runnable r = shared(runs, done);
		List<String> calls = Collections.synchronizedList(new ArrayList<>());
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), named()) {
			@Override
			public BlockingQueue<Runnable> getQueue() {
				calls.add("getQueue");
				return super.getQueue();
			}

			@Override
			public void execute(Runnable command) {
				calls.add("execute");
				super.execute(command);
			}
		};
		pool.prestartAllCoreThreads();
		try (Owner a = a(); Owner b = b()) {
			a.run(() -> pool.execute(r));
			b.run(() -> pool.submit(r));
			await(done);
			fact("applicationCalls", new ArrayList<>(calls));
			finish(pool);
			fact("runs", runs.get());
		}
	}

	/** An application consumer thread, not a pool worker, takes and drops tasks and stays alive. */
	static void consumerReleases() throws Exception {
		List<WeakReference<Object>> references = Collections.synchronizedList(new ArrayList<>());
		LinkedBlockingQueue<Runnable> linked = new LinkedBlockingQueue<>();
		ArrayBlockingQueue<Runnable> array = new ArrayBlockingQueue<>(2);
		SynchronousQueue<Runnable> handoff = new SynchronousQueue<>();
		CountDownLatch consumed = new CountDownLatch(1);
		CountDownLatch finish = new CountDownLatch(1);
		AtomicInteger taken = new AtomicInteger();
		Thread consumer = new Thread(() -> {
			try {
				if (linked.take() != null) taken.incrementAndGet();
				if (array.take() != null) taken.incrementAndGet();
				if (handoff.take() != null) taken.incrementAndGet();
			} catch (InterruptedException interrupted) {
				throw new AssertionError(interrupted);
			}
			consumed.countDown();
			await(finish);
		}, "application-consumer");
		try (Owner a = a()) {
			a.run(() -> {
				Removable first = new Removable();
				Removable second = new Removable();
				references.add(new WeakReference<>(first));
				references.add(new WeakReference<>(second));
				linked.add(first);
				array.add(second);
			});
			consumer.start();
			a.run(() -> {
				Removable third = new Removable();
				references.add(new WeakReference<>(third));
				try {
					handoff.put(third);
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
			});
			await(consumed);
			fact("taken", taken.get());
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			boolean collected = false;
			while (!collected && System.nanoTime() < deadline) {
				System.gc();
				collected = references.stream().allMatch(reference -> reference.get() == null);
				if (!collected) Thread.sleep(20);
			}
			fact("consumedTasksCollectedWhileConsumerAlive", collected);
			finish.countDown();
			consumer.join(15000);
		}
	}

	// ---- stress ---------------------------------------------------------------------------

	/** Eight owners share one Runnable across three queue families; accepted counts are kept here. */
	static void stress(Path out) throws Exception {
		int owners = 8;
		int submissions = Integer.getInteger("stress.submissions", 2000);
		AtomicInteger runs = new AtomicInteger();
		Runnable r = QueueOccurrenceWork::worker;
		Runnable counted = () -> {
			r.run();
			runs.incrementAndGet();
		};
		List<ThreadPoolExecutor> pools = List.of(
				new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), named()),
				new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4), named()),
				new ThreadPoolExecutor(0, 4, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), named()));
		Map<String, Integer> accepted = new TreeMap<>();
		List<Owner> live = new ArrayList<>();
		try {
			for (int i = 0; i < owners; i++) live.add(new Owner("S" + i, null));
			for (int i = 0; i < owners; i++) {
				int index = i;
				live.get(i).async(() -> {
					int ok = 0;
					for (int n = 0; n < submissions; n++) {
						try {
							pools.get((n + index) % pools.size()).execute(counted);
							ok++;
						} catch (RejectedExecutionException saturated) {
							// Counted outside the agent: only accepted submissions may own a hit.
						}
					}
					return ok;
				});
			}
			int total = 0;
			for (int i = 0; i < owners; i++) {
				int ok = (Integer) live.get(i).join();
				accepted.put("S" + i, ok);
				total += ok;
			}
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			while (runs.get() < total && System.nanoTime() < deadline) Thread.onSpinWait();
			fact("allAcceptedRan", runs.get() == total);
			for (ThreadPoolExecutor pool : pools) finish(pool);
		} finally {
			for (Owner owner : live) owner.close();
		}
		List<String> lines = new ArrayList<>();
		accepted.forEach((owner, count) -> lines.add(owner + "=" + count));
		Files.write(out.resolve("accepted.txt"), lines);
	}
}
