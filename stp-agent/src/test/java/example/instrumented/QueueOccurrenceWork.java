// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.instrumented;

/** Production methods of the queue occurrence fixture. Each name identifies one execution path. */
public final class QueueOccurrenceWork {
	private QueueOccurrenceWork() {
	}

	public static void directA() {
	}

	public static void directB() {
	}

	public static void directC() {
	}

	/** Called once per worker execution of the shared Runnable. */
	public static void worker() {
	}

	/** Called by the shared Callable. */
	public static String call() {
		return "called";
	}

	/** Called by the failing Callable before it throws. */
	public static void fail() {
	}

	/** Called by a pool's beforeExecute. */
	public static void before() {
	}

	/** Called by a pool's afterExecute. */
	public static void after() {
	}

	/** Called by a pool's terminated(). */
	public static void terminated() {
	}

	/** Called by tasks that only fill a queue and are expected to be removed. */
	public static void removed() {
	}
}
