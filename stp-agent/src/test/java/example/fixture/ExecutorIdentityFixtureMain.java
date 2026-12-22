// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.fixture;

import com.sap.oss.smarttestpicker.runtime.RuntimeContextRegistry;
import com.sap.oss.smarttestpicker.runtime.RuntimeContextService;
import com.sap.oss.smarttestpicker.runtime.model.TestIdentity;
import com.sap.oss.smarttestpicker.runtime.model.TestResult;
import example.instrumented.ExecutorIdentityWork;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Identity-sensitive application boundaries and a real, prestarted, single-worker executor. */
public final class ExecutorIdentityFixtureMain {
	private static final RuntimeContextService CONTEXT = RuntimeContextRegistry.current().orElse(null);
	private ExecutorIdentityFixtureMain() { }

	public static void main(String[] args) throws Exception {
		String scenario = args[0];
		if (scenario.startsWith("factory")) factory(scenario.endsWith("callable"));
		else if (scenario.equals("reverse") || scenario.equals("equal")) reverse(scenario.equals("equal"));
		else if (scenario.equals("reuse")) reuse();
		else if (scenario.equals("completion")) completion();
		else if (scenario.equals("rejection")) rejection();
		else queue(scenario.equals("remove"), scenario.equals("cancel"));
		System.out.println("identity-fixture-ok " + scenario);
	}

	private static TestIdentity begin(String owner) {
		TestIdentity identity = new TestIdentity(owner, owner, "fixture.ExecutorIdentityTests", owner,
				"", "fixture", "identity-run", CONTEXT == null ? "plain" : CONTEXT.jvmId());
		if (CONTEXT != null) CONTEXT.beginTest(identity);
		ExecutorIdentityWork.direct();
		return identity;
	}
	private static void end(TestIdentity identity) {
		if (CONTEXT != null) CONTEXT.endTest(identity, TestResult.successful());
	}
	private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
	private static ThreadPoolExecutor pool() {
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
		pool.prestartAllCoreThreads();
		return pool;
	}
	private static void close(ThreadPoolExecutor pool) throws InterruptedException {
		pool.shutdownNow();
		check(pool.awaitTermination(10, TimeUnit.SECONDS), "worker termination");
	}
	private static CountDownLatch block(ThreadPoolExecutor pool) throws Exception {
		CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
		pool.execute(() -> {
			entered.countDown();
			try { check(release.await(10, TimeUnit.SECONDS), "bounded blocker"); }
			catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
		});
		check(entered.await(10, TimeUnit.SECONDS), "worker is occupied");
		return release;
	}
	private static void drain(ThreadPoolExecutor pool) throws Exception {
		pool.submit(() -> { }).get(10, TimeUnit.SECONDS);
	}
	private static void marker(String owner) {
		if (owner.equals("first")) ExecutorIdentityWork.first(); else ExecutorIdentityWork.second();
	}

	private static void factory(boolean callable) {
		var identity = begin("first");
		var order = new ArrayList<String>();
		var delegate = new RecordingDelegate(order);
		var factory = new Factory(order);
		var application = new ApplicationExecutor(factory, delegate);
		Runnable input = () -> { }, applicationWrapper = () -> input.run();
		Callable<Object> callableInput = () -> input, callableWrapper = () -> callableInput.call();
		factory.result = callable ? callableWrapper : applicationWrapper;
		if (callable) check(application.submit(callableInput) == delegate.result, "delegate future identity");
		else application.execute(input);
		end(identity);
		boolean factorySame = factory.received == (callable ? callableInput : input);
		boolean delegateSame = delegate.received == factory.result;
		System.out.println("factorySame=" + factorySame + " delegateSame=" + delegateSame + " order=" + order);
		check(order.equals(List.of("factory", "delegate")), "factory/delegate call count and order");
		check(factorySame, "factory must receive original application task");
		check(delegateSame, "delegate must receive application-created wrapper");
	}

	private static void queue(boolean remove, boolean cancel) throws Exception {
		var pool = pool();
		boolean referencesPreserved = true;
		try {
			for (String owner : List.of("first", "second")) {
				var release = block(pool);
				var identity = begin(owner);
				AtomicInteger runs = new AtomicInteger();
				Runnable pending = () -> { runs.incrementAndGet(); marker(owner); };
				boolean same = true, removed = false;
				try {
					if (cancel) {
						Future<?> future = pool.submit(pending);
						check(future.cancel(false) && future.isCancelled(), "pending future cancellation");
					} else {
						pool.execute(pending);
						same = pool.getQueue().peek() == pending;
						if (remove) removed = pool.remove(pending);
					}
				} finally { release.countDown(); }
				drain(pool);
				end(identity);
				System.out.println(owner + " hidden=" + pending.getClass().isHidden() + " queueSame=" + same
						+ " removed=" + removed + " runs=" + runs.get());
				referencesPreserved &= same;
				check(!remove || removed, "remove(original) must succeed");
				check(runs.get() == (remove || cancel ? 0 : 1), "actual execution count");
			}
		} finally { close(pool); }
		check(referencesPreserved, "queue must contain the original Runnable");
	}

	private static void reuse() throws Exception {
		var pool = pool();
		var release = block(pool);
		AtomicInteger runs = new AtomicInteger();
		Runnable pending = () -> { runs.incrementAndGet(); ExecutorIdentityWork.second(); };
		boolean removed, same;
		try {
			var first = begin("first");
			pool.execute(pending);
			same = pool.getQueue().peek() == pending;
			removed = pool.remove(pending);
			end(first);
			var second = begin("second");
			pool.execute(pending);
			release.countDown();
			drain(pool);
			end(second);
		} finally { release.countDown(); close(pool); }
		System.out.println("reuse queueSame=" + same + " removed=" + removed + " runs=" + runs.get());
		check(same && removed && runs.get() == 1, "removed task must run once, only after B resubmits it");
	}

	private static void reverse(boolean equal) throws Exception {
		var pool = pool();
		var submitted = new ArrayList<Runnable>();
		Executor recorder = submitted::add;
		AtomicInteger invocations = new AtomicInteger();
		Runnable shared = () -> marker(invocations.getAndIncrement() == 0 ? "second" : "first");
		Runnable a = equal ? new EqualTask("first") : shared;
		Runnable b = equal ? new EqualTask("second") : shared;
		try {
			var first = begin("first"); recorder.execute(a);
			if (CONTEXT != null) CONTEXT.suspendTest(first);
			var second = begin("second"); recorder.execute(b);
			if (CONTEXT != null) CONTEXT.suspendTest(second);
			pool.submit(submitted.get(1)).get(10, TimeUnit.SECONDS);
			pool.submit(submitted.get(0)).get(10, TimeUnit.SECONDS);
			check(pool.submit(() -> RuntimeContextRegistry.current().map(c -> c.currentTest().isEmpty()).orElse(true))
					.get(10, TimeUnit.SECONDS), "worker context restored");
			if (CONTEXT != null) CONTEXT.resumeTest(first); end(first);
			if (CONTEXT != null) CONTEXT.resumeTest(second); end(second);
			check(submitted.get(0) == a && submitted.get(1) == b, "recorded references must be unchanged");
			if (!equal) check(invocations.get() == 2, "both submissions run exactly once");
		} finally { close(pool); }
	}

	private static void completion() throws Exception {
		var pool = pool();
		try {
			Object expected = new Object();
			var first = begin("first");
			check(pool.submit(() -> { ExecutorIdentityWork.first(); return expected; }).get(10, TimeUnit.SECONDS)
					== expected, "callable return identity");
			end(first);
			RuntimeException failure = new IllegalArgumentException("original failure");
			var second = begin("second");
			try {
				pool.submit((Callable<Object>) () -> { ExecutorIdentityWork.second(); throw failure; }).get(10, TimeUnit.SECONDS);
				throw new AssertionError("missing exception");
			} catch (ExecutionException caught) { check(caught.getCause() == failure, "original exception cause"); }
			end(second);
			check(pool.submit(() -> RuntimeContextRegistry.current().map(c -> c.currentTest().isEmpty()).orElse(true))
					.get(10, TimeUnit.SECONDS), "worker context restored after exception");
		} finally { close(pool); }
	}

	private static void rejection() throws Exception {
		var pool = pool();
		AtomicReference<Runnable> rejected = new AtomicReference<>();
		var failure = new RejectedExecutionException("original rejection");
		pool.setRejectedExecutionHandler((task, executor) -> { rejected.set(task); throw failure; });
		close(pool);
		Runnable task = () -> { throw new AssertionError("rejected task executed"); };
		var identity = begin("first");
		try { pool.execute(task); throw new AssertionError("missing rejection"); }
		catch (RejectedExecutionException caught) { check(caught == failure, "original rejection object"); }
		end(identity);
		check(rejected.get() == task, "rejection handler receives original task");
	}

	private static final class EqualTask implements Runnable {
		private final String owner;
		EqualTask(String owner) { this.owner = owner; }
		@Override public void run() { marker(owner); }
		@Override public boolean equals(Object other) { return other instanceof EqualTask; }
		@Override public int hashCode() { return 1; }
	}
	private static class RecordingDelegate extends AbstractExecutorService {
		final List<String> order;
		Object received;
		final Future<Object> result = CompletableFuture.completedFuture(new Object());
		RecordingDelegate(List<String> order) { this.order = order; }
		@Override public void execute(Runnable task) { received = task; order.add("delegate"); }
		@Override @SuppressWarnings("unchecked") public <T> Future<T> submit(Callable<T> task) {
			received = task; order.add("delegate"); return (Future<T>) result;
		}
		@Override public void shutdown() { }
		@Override public List<Runnable> shutdownNow() { return List.of(); }
		@Override public boolean isShutdown() { return false; }
		@Override public boolean isTerminated() { return false; }
		@Override public boolean awaitTermination(long timeout, TimeUnit unit) { return false; }
	}
	private static final class Factory {
		final List<String> order;
		Object received, result;
		Factory(List<String> order) { this.order = order; }
		Runnable create(Runnable task) { order.add("factory"); received = task; return (Runnable) result; }
		@SuppressWarnings("unchecked") <T> Callable<T> create(Callable<T> task) {
			order.add("factory"); received = task; return (Callable<T>) result;
		}
	}
	private static final class ApplicationExecutor extends AbstractExecutorService {
		final Factory factory;
		final RecordingDelegate delegate;
		ApplicationExecutor(Factory factory, RecordingDelegate delegate) { this.factory = factory; this.delegate = delegate; }
		@Override public void execute(Runnable task) { delegate.execute(factory.create(task)); }
		@Override public <T> Future<T> submit(Callable<T> task) { return delegate.submit(factory.create(task)); }
		@Override public void shutdown() { }
		@Override public List<Runnable> shutdownNow() { return List.of(); }
		@Override public boolean isShutdown() { return false; }
		@Override public boolean isTerminated() { return false; }
		@Override public boolean awaitTermination(long timeout, TimeUnit unit) { return false; }
	}
}
