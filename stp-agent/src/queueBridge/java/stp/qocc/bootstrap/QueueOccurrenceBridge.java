// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package stp.qocc.bootstrap;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * Bootstrap-side state for the queue occurrence experiment. The submitting owner is attached to the
 * place the JDK uses for one accepted submission (array slot, list node, synchronous handoff,
 * scheduled task, new worker's first task), never to the task reference.
 *
 * <p>Several hooks run while the JDK holds the queue lock. They only read thread-locals through the
 * capture handler, touch these maps and return: no blocking, no global monitor, no logging, no
 * application callbacks. Non-Runnable elements leave before any map access. Owner snapshots are
 * opaque objects created by the system-loaded runtime.
 */
public final class QueueOccurrenceBridge {
	/** Submitted while no owner was active. */
	public static final Object NONE = new Marker("NONE");
	/** The occurrence could not be identified; a production hit must invalidate collection. */
	public static final Object UNKNOWN = new Marker("UNKNOWN");
	/** The pool's queue is outside the supported families; leave the worker untouched. */
	public static final Object PASS = new Marker("PASS");

	private static volatile boolean active;
	private static volatile Supplier<Object> capture;
	private static volatile BiFunction<Object, Object, Runnable> attach;

	private static final ThreadLocal<Object[]> TAKEN = new ThreadLocal<>();
	/** Set only while ThreadPoolExecutor.getTask polls its own queue; other consumers record nothing. */
	private static final ThreadLocal<Boolean> TAKING = new ThreadLocal<>();
	private static final ThreadLocal<Object> PENDING = new ThreadLocal<>();
	private static final ThreadLocal<Boolean> INSIDE = new ThreadLocal<>();
	private static final WeakMap<Object> OWNERS = new WeakMap<>();
	private static final WeakMap<Shadow> SHADOWS = new WeakMap<>();
	private static final Class<?> DELAYED_WORK_QUEUE = delayedWorkQueue();
	private static final ClassValue<Boolean> SUPPORTED = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return ArrayBlockingQueue.class.isAssignableFrom(type) || LinkedBlockingQueue.class.isAssignableFrom(type)
					|| SynchronousQueue.class.isAssignableFrom(type)
					|| DELAYED_WORK_QUEUE != null && DELAYED_WORK_QUEUE.isAssignableFrom(type);
		}
	};

	private QueueOccurrenceBridge() {
	}

	public static void install(Supplier<Object> captureOwner, BiFunction<Object, Object, Runnable> attachOwner) {
		capture = captureOwner;
		attach = attachOwner;
	}

	public static void activate(boolean value) {
		active = value;
	}

	public static boolean active() {
		return active;
	}

	/** True for queue families whose every accepted insertion and removal is hooked. */
	public static boolean supportedQueue(BlockingQueue<?> queue) {
		return queue != null && SUPPORTED.get(queue.getClass());
	}

	/** Retained entries, for leak checks only. */
	public static int retained() {
		return OWNERS.size() + SHADOWS.size();
	}

	private static Object capture() {
		Supplier<Object> handler = capture;
		if (handler == null) return NONE;
		if (INSIDE.get() != null) return UNKNOWN; // A re-entrant capture is never guessed.
		INSIDE.set(Boolean.TRUE);
		try {
			Object owner = handler.get();
			return owner == null ? NONE : owner;
		} catch (Throwable failure) {
			return UNKNOWN;
		} finally {
			INSIDE.remove();
		}
	}

	private static void taken(Object element, Object owner) {
		if (TAKING.get() != null) TAKEN.set(new Object[] {element, owner == null ? UNKNOWN : owner});
	}

	// ---- ArrayBlockingQueue: a shadow of items[], touched only under the queue's own lock ----------

	private static final class Shadow {
		final Object[] item;
		final Object[] owner;

		Shadow(int length) {
			item = new Object[length];
			owner = new Object[length];
		}

		void clear(int index) {
			item[index] = null;
			owner[index] = null;
		}
	}

	/** enqueue(e), before the element is stored at putIndex. */
	public static void abqPut(Object[] items, int index, Object element) {
		if (!active || !(element instanceof Runnable)) return;
		Shadow shadow = SHADOWS.get(items);
		if (shadow == null) SHADOWS.put(items, shadow = new Shadow(items.length));
		shadow.item[index] = element;
		shadow.owner[index] = capture();
	}

	/** dequeue(), before the element at takeIndex is removed. */
	public static void abqTake(Object[] items, int index) {
		Object element = items[index];
		if (!active || !(element instanceof Runnable)) return;
		Shadow shadow = SHADOWS.get(items);
		Object owner = UNKNOWN;
		if (shadow != null) {
			if (shadow.item[index] == element) owner = shadow.owner[index];
			shadow.clear(index);
		}
		taken(element, owner);
	}

	/** removeAt(i), before the queue shifts later entries; mirrors the same shift. */
	public static void abqRemoveAt(Object[] items, int takeIndex, int putIndex, int removeIndex) {
		if (!active || SHADOWS.isEmpty()) return;
		Shadow shadow = SHADOWS.get(items);
		if (shadow == null) return;
		int i = removeIndex;
		if (removeIndex != takeIndex) {
			for (int next;; i = next) {
				next = i + 1 == items.length ? 0 : i + 1;
				if (next == putIndex) break;
				shadow.item[i] = shadow.item[next];
				shadow.owner[i] = shadow.owner[next];
			}
		}
		shadow.clear(i);
	}

	/** Replaces {@code es[w] = from[i]} in the bulk-removal compaction loop. */
	public static void abqMove(Object[] es, int to, Object[] from, int index) {
		es[to] = from[index];
		if (!active || SHADOWS.isEmpty()) return;
		Shadow shadow = SHADOWS.get(es);
		if (shadow == null) return;
		Shadow source = es == from ? shadow : SHADOWS.get(from);
		shadow.item[to] = source == null ? null : source.item[index];
		shadow.owner[to] = source == null ? null : source.owner[index];
	}

	/** Replaces {@code es[i] = v} in drainTo and circularClear. */
	public static void abqStore(Object[] es, int index, Object value) {
		es[index] = value;
		if (!active || SHADOWS.isEmpty()) return;
		Shadow shadow = SHADOWS.get(es);
		if (shadow != null) shadow.clear(index);
	}

	// ---- LinkedBlockingQueue: one node per insertion ----------------------------------------------

	public static void nodePut(Object node, Object element) {
		if (active && element instanceof Runnable) OWNERS.put(node, capture());
	}

	public static void nodeTake(Object node, Object element) {
		if (active && element instanceof Runnable) taken(element, OWNERS.remove(node));
	}

	// ---- SynchronousQueue: the element is invisible while in transit ------------------------------

	private static final class Envelope {
		final Object element;
		final Object owner;

		Envelope(Object element, Object owner) {
			this.element = element;
			this.owner = owner;
		}
	}

	public static Object seal(Object element) {
		return active && element instanceof Runnable ? new Envelope(element, capture()) : element;
	}

	/** Always unwraps, so an envelope can never escape to application code. */
	public static Object unseal(Object value) {
		if (!(value instanceof Envelope envelope)) return value;
		if (active) taken(envelope.element, envelope.owner);
		return envelope.element;
	}

	// ---- ScheduledThreadPoolExecutor.DelayedWorkQueue: one task object per submission ------------

	public static void scheduledPut(Object task) {
		if (!active || task == null) return;
		OWNERS.put(task, OWNERS.contains(task) ? UNKNOWN : capture());
	}

	public static void scheduledTake(Object task) {
		if (active) taken(task, OWNERS.remove(task));
	}

	public static void scheduledIndex(Object task, int index) {
		if (active && index < 0 && task != null) OWNERS.remove(task);
	}

	// ---- ThreadPoolExecutor ----------------------------------------------------------------------

	/** Worker constructor, on the submitting thread, when the submission becomes a first task. */
	public static void worker(Object worker, Object firstTask) {
		if (active && firstTask != null) OWNERS.put(worker, capture());
	}

	/** runWorker entry: the first task's owner. */
	public static void workerStart(Object worker) {
		if (!active) return;
		Object owner = OWNERS.remove(worker);
		if (owner != null) PENDING.set(owner);
	}

	/** getTask, immediately before poll or take. */
	public static void clearTaken() {
		TAKEN.remove();
		if (active) TAKING.set(Boolean.TRUE);
	}

	/** getTask, immediately after poll or take returned, with the pool's own workQueue field. */
	public static void bind(Object queue, Object task) {
		TAKING.remove();
		Object[] taken = TAKEN.get();
		TAKEN.remove();
		if (!active || task == null) return;
		if (!(queue instanceof BlockingQueue<?> blocking) || !supportedQueue(blocking)) {
			PENDING.set(PASS);
		} else {
			PENDING.set(taken != null && taken[0] == task ? taken[1] : UNKNOWN);
		}
	}

	private static final ThreadLocal<Runnable> RESTORE = new ThreadLocal<>();

	/**
	 * runWorker, directly after Worker.lock(): one owner for beforeExecute, the task and afterExecute.
	 * PASS and an inactive mechanism leave the worker's context untouched.
	 */
	public static void enter(Runnable task) {
		Object owner = PENDING.get();
		PENDING.remove();
		BiFunction<Object, Object, Runnable> handler = attach;
		if (!active || owner == PASS || handler == null) return;
		Runnable restore = null;
		INSIDE.set(Boolean.TRUE);
		try {
			restore = handler.apply(owner == null ? UNKNOWN : owner, task);
		} catch (Throwable failure) {
			// Never keep the thread's previous owner silently: count it, then try UNKNOWN.
			ACTIVATION_FAILURES.increment();
			try {
				restore = handler.apply(UNKNOWN, task);
			} catch (Throwable again) {
				ACTIVATION_FAILURES.increment();
			}
		} finally {
			INSIDE.remove();
		}
		if (restore != null) RESTORE.set(restore);
	}

	/** runWorker, before every Worker.unlock(); a no-op when nothing was activated. */
	public static void exit() {
		Runnable restore = RESTORE.get();
		if (restore == null) return;
		RESTORE.remove();
		try {
			restore.run();
		} catch (Throwable ignored) {
			// Restoration failures must not replace the task's own outcome.
		}
	}

	private static final java.util.concurrent.atomic.LongAdder ACTIVATION_FAILURES = new java.util.concurrent.atomic.LongAdder();

	/** Failed owner activations. Any non-zero value must make the fragment incomplete. */
	public static long activationFailures() {
		return ACTIVATION_FAILURES.sum();
	}

	private static Class<?> delayedWorkQueue() {
		try {
			return Class.forName("java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue", false, null);
		} catch (ClassNotFoundException absent) {
			return null;
		}
	}

	private static final class Marker {
		private final String name;

		Marker(String name) {
			this.name = name;
		}

		@Override
		public String toString() {
			return name;
		}
	}

	/** Identity keyed, weakly referenced map. Values must not reference their key. */
	private static final class WeakMap<V> {
		private final ReferenceQueue<Object> cleared = new ReferenceQueue<>();
		private final ConcurrentHashMap<Key, V> values = new ConcurrentHashMap<>();

		V get(Object key) {
			return values.get(new Key(key, null));
		}

		boolean contains(Object key) {
			return values.containsKey(new Key(key, null));
		}

		void put(Object key, V value) {
			expunge();
			values.put(new Key(key, cleared), value);
		}

		V remove(Object key) {
			expunge();
			return values.remove(new Key(key, null));
		}

		boolean isEmpty() {
			return values.isEmpty();
		}

		int size() {
			expunge();
			return values.size();
		}

		private void expunge() {
			for (Reference<?> reference; (reference = cleared.poll()) != null;) values.remove(reference);
		}
	}

	private static final class Key extends WeakReference<Object> {
		private final int hash;

		Key(Object referent, ReferenceQueue<Object> queue) {
			super(referent, queue);
			hash = System.identityHashCode(referent);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object other) {
			if (this == other) return true;
			if (!(other instanceof Key key)) return false;
			Object referent = get();
			return referent != null && referent == key.get();
		}
	}
}
