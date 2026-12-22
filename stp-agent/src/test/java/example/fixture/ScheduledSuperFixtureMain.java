// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.fixture;

import com.sap.oss.smarttestpicker.runtime.RuntimeContextRegistry;
import com.sap.oss.smarttestpicker.runtime.model.TestIdentity;
import com.sap.oss.smarttestpicker.runtime.model.TestResult;
import example.instrumented.ScheduledWorker;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Runs independently with and without the agent; every wait is bounded. */
public final class ScheduledSuperFixtureMain {
	private ScheduledSuperFixtureMain() { }

	public static void main(String[] args) throws Exception {
		String path = args[0], shape = args[1];
		boolean throwing = Boolean.parseBoolean(args[2]);
		ScheduledThreadPoolExecutor executor = path.equals("virtual") || path.equals("interface")
				? new ScheduledThreadPoolExecutor(1) : new DelegatingScheduler();
		executor.setRemoveOnCancelPolicy(true);
		// Start the worker before either test so thread creation cannot propagate test context.
		executor.prestartAllCoreThreads();
		AtomicReference<Thread> worker = new AtomicReference<>();
		try {
			for (String owner : new String[] {"first", "second"}) {
				var context = RuntimeContextRegistry.current().orElse(null);
				var identity = context == null ? null : new TestIdentity(owner, owner,
						"fixture.ScheduledSuperTests", owner, "", "fixture", "scheduled-run", context.jvmId());
				if (context != null) context.beginTest(identity);
				exercise(executor, path, shape, throwing, owner, worker);
				if (context != null) context.endTest(identity, TestResult.successful());
			}
			System.out.println("scheduled-super-ok " + path + " " + shape + " throwing=" + throwing);
		} finally {
			executor.shutdownNow();
			check(executor.awaitTermination(10, TimeUnit.SECONDS), "worker termination");
		}
	}

	private static void exercise(ScheduledThreadPoolExecutor executor, String path, String shape,
			boolean throwing, String owner, AtomicReference<Thread> worker) throws Exception {
		boolean periodic = shape.equals("rate") || shape.equals("delay");
		AtomicInteger calls = new AtomicInteger();
		CountDownLatch twice = new CountDownLatch(periodic ? 2 : 1);
		Thread submitting = Thread.currentThread();
		RuntimeException expected = new IllegalStateException("original task failure");
		Callable<Integer> action = () -> {
			Thread current = Thread.currentThread();
			check(current != submitting, "work must run on the scheduler worker");
			worker.compareAndSet(null, current);
			check(worker.get() == current, "the same worker must serve both tests");
			int value = owner.equals("first") ? ScheduledWorker.first() : ScheduledWorker.second();
			int invocation = calls.incrementAndGet();
			twice.countDown();
			if (throwing && (!periodic || invocation >= 2)) throw expected;
			return value;
		};
		Runnable runnable = () -> {
			try { action.call(); }
			catch (RuntimeException failure) { throw failure; }
			catch (Exception failure) { throw new AssertionError(failure); }
		};
		DelegatingScheduler observed = executor instanceof DelegatingScheduler scheduler ? scheduler : null;
		if (observed != null) observed.resetObservations();
		ScheduledFuture<?> future;
		if (path.equals("direct")) {
			future = switch (shape) {
				case "runnable" -> observed.enqueueRunnable(runnable, 7L, TimeUnit.MILLISECONDS);
				case "callable" -> observed.enqueueCallable(action, 7L, TimeUnit.MILLISECONDS);
				case "rate" -> observed.enqueueRate(runnable, 7L, 11L, TimeUnit.MILLISECONDS);
				case "delay" -> observed.enqueueDelay(runnable, 7L, 13L, TimeUnit.MILLISECONDS);
				default -> throw new AssertionError(shape);
			};
		} else if (path.equals("interface")) {
			ScheduledExecutorService service = executor;
			future = switch (shape) {
				case "runnable" -> service.schedule(runnable, 7L, TimeUnit.MILLISECONDS);
				case "callable" -> service.schedule(action, 7L, TimeUnit.MILLISECONDS);
				case "rate" -> service.scheduleAtFixedRate(runnable, 7L, 11L, TimeUnit.MILLISECONDS);
				case "delay" -> service.scheduleWithFixedDelay(runnable, 7L, 13L, TimeUnit.MILLISECONDS);
				default -> throw new AssertionError(shape);
			};
		} else {
			future = switch (shape) {
				case "runnable" -> executor.schedule(runnable, 7L, TimeUnit.MILLISECONDS);
				case "callable" -> executor.schedule(action, 7L, TimeUnit.MILLISECONDS);
				case "rate" -> executor.scheduleAtFixedRate(runnable, 7L, 11L, TimeUnit.MILLISECONDS);
				case "delay" -> executor.scheduleWithFixedDelay(runnable, 7L, 13L, TimeUnit.MILLISECONDS);
				default -> throw new AssertionError(shape);
			};
		}
		if (observed != null) {
			check(observed.overrides == (path.equals("direct") ? 0 : 1), "override dispatch count");
			check(observed.submissions == 1 && observed.decorations == 1, "exactly one superclass submission");
			check(observed.initial == 7L && observed.interval == (shape.equals("rate") ? 11L
					: shape.equals("delay") ? 13L : 0L), "long timing arguments preserved");
			check(observed.unit == TimeUnit.MILLISECONDS, "time unit preserved");
		}
		if (throwing) {
			try { future.get(10, TimeUnit.SECONDS); throw new AssertionError("missing task failure"); }
			catch (ExecutionException failure) { check(failure.getCause() == expected, "original exception cause"); }
		} else if (periodic) {
			check(twice.await(10, TimeUnit.SECONDS), "repeated executions");
			check(future.cancel(false) && future.isCancelled(), "successful periodic cancellation");
		} else {
			Object value = future.get(10, TimeUnit.SECONDS);
			check(shape.equals("callable") ? Integer.valueOf(owner.equals("first") ? 101 : 202).equals(value)
					: value == null, "original future result");
		}
		// Drain the single worker before closing the current test, including any tick already in flight.
		executor.submit(() -> { }).get(10, TimeUnit.SECONDS);
		check(periodic ? calls.get() >= 2 : calls.get() == 1, "execution count");
		check(future.isDone(), "future completion");
	}

	private static void check(boolean value, String message) {
		if (!value) throw new AssertionError(message);
	}

	/** Records the arguments that reach the superclass, without relying on elapsed-time guesses. */
	public static class RecordingScheduler extends ScheduledThreadPoolExecutor {
		int submissions, decorations;
		long initial, interval;
		TimeUnit unit;
		RecordingScheduler() { super(1); }
		private void submitted(long first, long second, TimeUnit timeUnit) {
			submissions++; initial = first; interval = second; unit = timeUnit;
		}
		@Override public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit timeUnit) {
			submitted(delay, 0, timeUnit); return super.schedule(task, delay, timeUnit);
		}
		@Override public <V> ScheduledFuture<V> schedule(Callable<V> task, long delay, TimeUnit timeUnit) {
			submitted(delay, 0, timeUnit); return super.schedule(task, delay, timeUnit);
		}
		@Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long delay, long period, TimeUnit timeUnit) {
			submitted(delay, period, timeUnit); return super.scheduleAtFixedRate(task, delay, period, timeUnit);
		}
		@Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delay, long interval, TimeUnit timeUnit) {
			submitted(delay, interval, timeUnit); return super.scheduleWithFixedDelay(task, delay, interval, timeUnit);
		}
		@Override protected <V> RunnableScheduledFuture<V> decorateTask(Runnable task, RunnableScheduledFuture<V> future) {
			decorations++; return future;
		}
		@Override protected <V> RunnableScheduledFuture<V> decorateTask(Callable<V> task, RunnableScheduledFuture<V> future) {
			decorations++; return future;
		}
	}

	public static final class DelegatingScheduler extends RecordingScheduler {
		int overrides;
		void resetObservations() { overrides = 0; submissions = 0; decorations = 0; }
		@Override public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
			overrides++; return super.schedule(task, delay, unit);
		}
		@Override public <V> ScheduledFuture<V> schedule(Callable<V> task, long delay, TimeUnit unit) {
			overrides++; return super.schedule(task, delay, unit);
		}
		@Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long delay, long period, TimeUnit unit) {
			overrides++; return super.scheduleAtFixedRate(task, delay, period, unit);
		}
		@Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long delay, long interval, TimeUnit unit) {
			overrides++; return super.scheduleWithFixedDelay(task, delay, interval, unit);
		}
		ScheduledFuture<?> enqueueRunnable(Runnable task, long delay, TimeUnit unit) {
			return super.schedule(task, delay, unit);
		}
		<V> ScheduledFuture<V> enqueueCallable(Callable<V> task, long delay, TimeUnit unit) {
			return super.schedule(task, delay, unit);
		}
		ScheduledFuture<?> enqueueRate(Runnable task, long delay, long period, TimeUnit unit) {
			return super.scheduleAtFixedRate(task, delay, period, unit);
		}
		ScheduledFuture<?> enqueueDelay(Runnable task, long delay, long interval, TimeUnit unit) {
			return super.scheduleWithFixedDelay(task, delay, interval, unit);
		}
	}
}
