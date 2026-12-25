// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Opt-in experiment: transforms exactly six JDK classes so that the submitting owner can travel with
 * each queue occurrence. Every class is global to the JVM; the bridge decides at runtime whether a
 * hook does anything. Missing shapes never fail the class: the required-hook check deactivates the
 * mechanism instead.
 */
final class QueueOccurrenceTransformer implements ClassFileTransformer {
	static final String J = "java/util/concurrent/";
	static final String BRIDGE = "stp/qocc/bootstrap/QueueOccurrenceBridge";
	private static final String OBJECT = "Ljava/lang/Object;";
	private static final String OBJECTS = "[Ljava/lang/Object;";

	/** Required hook sites per class. Each must be installed at least once. */
	static final Map<String, Set<String>> REQUIRED = Map.of(
			J + "ArrayBlockingQueue", Set.of("enqueue", "dequeue", "removeAt", "bulkRemoveModified", "circularClear", "drainTo"),
			J + "LinkedBlockingQueue", Set.of("enqueue", "dequeue"),
			J + "SynchronousQueue", Set.of("put", "offer", "take", "poll"),
			J + "ScheduledThreadPoolExecutor$DelayedWorkQueue", Set.of("offer", "finishPoll", "setIndex"),
			J + "ThreadPoolExecutor$Worker", Set.of("<init>"),
			J + "ThreadPoolExecutor", Set.of("runWorker.lock", "runWorker.unlock", "runWorker.start", "getTask.poll", "getTask.take"));

	/**
	 * Exact number of hook sites per class, identical on JDK 17 and 21 (javap checked). Any other number
	 * means an unknown JDK shape: the class stays untransformed and the mechanism inactive.
	 */
	static final Map<String, Map<String, Integer>> COUNTS = Map.of(
			J + "ArrayBlockingQueue", Map.of("enqueue", 1, "dequeue", 1, "removeAt", 1, "bulkRemoveModified", 2,
					"circularClear", 1, "drainTo", 1),
			J + "LinkedBlockingQueue", Map.of("enqueue", 1, "dequeue", 1),
			J + "SynchronousQueue", Map.of("put", 1, "offer", 2, "take", 1, "poll", 2),
			J + "ScheduledThreadPoolExecutor$DelayedWorkQueue", Map.of("offer", 1, "finishPoll", 1, "setIndex", 1),
			J + "ThreadPoolExecutor$Worker", Map.of("<init>", 1),
			J + "ThreadPoolExecutor", Map.of("runWorker.lock", 1, "runWorker.unlock", 3, "runWorker.start", 1,
					"getTask.poll", 1, "getTask.take", 1));

	private final String skipped;
	/** Test only, "SimpleClass#site": leaves the first occurrence of one hook site uninstrumented. */
	private final String droppedSite;
	private final Map<String, Set<String>> installed = new ConcurrentHashMap<>();
	private final Map<String, Map<String, Integer>> found = new ConcurrentHashMap<>();

	QueueOccurrenceTransformer(String skipped) {
		this(skipped, null);
	}

	QueueOccurrenceTransformer(String skipped, String droppedSite) {
		this.skipped = skipped == null || skipped.isBlank() ? null : skipped;
		this.droppedSite = droppedSite == null || droppedSite.isBlank() ? null : droppedSite;
	}

	/** Hook sites found per class and site, for diagnostics. */
	Map<String, Map<String, Integer>> found() {
		return new TreeMap<>(found);
	}

	/** Collects installed sites; may decline one site for the dropped-site test. */
	private static final class Sites {
		final Set<String> names = new TreeSet<>();
		final Map<String, Integer> counts = new TreeMap<>();
		private String drop;

		Sites(String drop) {
			this.drop = drop;
		}

		/** True if the site may be instrumented; records it. */
		boolean take(String site) {
			if (site.equals(drop)) {
				drop = null;
				return false;
			}
			names.add(site);
			counts.merge(site, 1, Integer::sum);
			return true;
		}
	}

	/** Required sites that were not installed, per class. Empty when the mechanism is complete. */
	Map<String, Set<String>> missing() {
		Map<String, Set<String>> result = new TreeMap<>();
		REQUIRED.forEach((type, sites) -> {
			Set<String> absent = new TreeSet<>(sites);
			absent.removeAll(installed.getOrDefault(type, Set.of()));
			if (!absent.isEmpty()) result.put(type, absent);
		});
		return result;
	}

	boolean seen(String internalName) {
		return installed.containsKey(internalName);
	}

	@Override
	public byte[] transform(ClassLoader loader, String name, Class<?> redefining, ProtectionDomain domain, byte[] bytes) {
		if (loader != null || name == null || bytes == null || !REQUIRED.containsKey(name)) return null;
		if (skipped != null && name.endsWith(skipped)) return null;
		try {
			ClassReader reader = new ClassReader(bytes);
			ClassNode node = new ClassNode(Opcodes.ASM9);
			reader.accept(node, 0);
			String simple = name.substring(J.length());
			Sites sites = new Sites(droppedSite != null && droppedSite.startsWith(simple + "#")
					? droppedSite.substring(simple.length() + 1) : null);
			for (MethodNode method : node.methods) {
				switch (simple) {
					case "ArrayBlockingQueue" -> arrayQueue(name, method, sites);
					case "LinkedBlockingQueue" -> linkedQueue(name, method, sites);
					case "SynchronousQueue" -> synchronousQueue(method, sites);
					case "ScheduledThreadPoolExecutor$DelayedWorkQueue" -> delayedQueue(method, sites);
					case "ThreadPoolExecutor$Worker" -> worker(method, sites);
					case "ThreadPoolExecutor" -> pool(method, sites);
					default -> { }
				}
			}
			found.put(name, Map.copyOf(sites.counts));
			if (!sites.counts.equals(COUNTS.get(name))) {
				installed.put(name, Set.of());
				System.err.println("[stp-queue-occurrence] unexpected shape of " + name + ": found=" + sites.counts
						+ " expected=" + new TreeMap<>(COUNTS.get(name)));
				return null;
			}
			installed.put(name, Set.copyOf(sites.names));
			if (sites.names.isEmpty()) return null;
			ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
			node.accept(writer);
			return writer.toByteArray();
		} catch (Throwable failure) {
			installed.put(name, Set.of());
			System.err.println("[stp-queue-occurrence] transformation failed for " + name + ": " + failure);
			return null;
		}
	}

	private static MethodInsnNode hook(String name, String descriptor) {
		return new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, name, descriptor, false);
	}

	private static VarInsnNode load(int slot) {
		return new VarInsnNode(Opcodes.ALOAD, slot);
	}

	private static InsnList list(AbstractInsnNode... instructions) {
		InsnList result = new InsnList();
		for (AbstractInsnNode instruction : instructions) result.add(instruction);
		return result;
	}

	private static void arrayQueue(String owner, MethodNode method, Sites sites) {
		FieldInsnNode items = new FieldInsnNode(Opcodes.GETFIELD, owner, "items", OBJECTS);
		switch (method.name) {
			case "enqueue" -> {
				if (!sites.take("enqueue")) return;
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "putIndex", "I"), load(1),
						hook("abqPut", "(" + OBJECTS + "I" + OBJECT + ")V")));
			}
			case "dequeue" -> {
				if (!sites.take("dequeue")) return;
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "takeIndex", "I"),
						hook("abqTake", "(" + OBJECTS + "I)V")));
			}
			case "removeAt" -> {
				if (!sites.take("removeAt")) return;
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "takeIndex", "I"), load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "putIndex", "I"), new VarInsnNode(Opcodes.ILOAD, 1),
						hook("abqRemoveAt", "(" + OBJECTS + "III)V")));
			}
			case "bulkRemoveModified" -> {
				for (AbstractInsnNode instruction : method.instructions.toArray()) {
					if (instruction.getOpcode() == Opcodes.AALOAD && instruction.getNext() != null
							&& instruction.getNext().getOpcode() == Opcodes.AASTORE) {
						if (!sites.take("bulkRemoveModified")) continue;
						method.instructions.remove(instruction.getNext());
						method.instructions.set(instruction, hook("abqMove", "(" + OBJECTS + "I" + OBJECTS + "I)V"));
					}
				}
			}
			case "circularClear", "drainTo" -> {
				for (AbstractInsnNode instruction : method.instructions.toArray()) {
					if (instruction.getOpcode() == Opcodes.AASTORE) {
						if (!sites.take(method.name)) continue;
						method.instructions.set(instruction, hook("abqStore", "(" + OBJECTS + "I" + OBJECT + ")V"));
					}
				}
			}
			default -> { }
		}
	}

	private static void linkedQueue(String owner, MethodNode method, Sites sites) {
		String node = owner + "$Node";
		if (method.name.equals("enqueue")) {
			if (!sites.take("enqueue")) return;
			method.instructions.insert(list(load(1), load(1), new FieldInsnNode(Opcodes.GETFIELD, node, "item", OBJECT),
					hook("nodePut", "(" + OBJECT + OBJECT + ")V")));
		} else if (method.name.equals("dequeue")) {
			if (!sites.take("dequeue")) return;
			InsnList prefix = new InsnList();
			for (int i = 0; i < 2; i++) {
				prefix.add(load(0));
				prefix.add(new FieldInsnNode(Opcodes.GETFIELD, owner, "head", "L" + node + ";"));
				prefix.add(new FieldInsnNode(Opcodes.GETFIELD, node, "next", "L" + node + ";"));
			}
			prefix.add(new FieldInsnNode(Opcodes.GETFIELD, node, "item", OBJECT));
			prefix.add(hook("nodeTake", "(" + OBJECT + OBJECT + ")V"));
			method.instructions.insert(prefix);
		}
	}

	private static void synchronousQueue(MethodNode method, Sites sites) {
		if ((method.access & Opcodes.ACC_PUBLIC) == 0) return;
		if ((method.name.equals("put") || method.name.equals("offer")) && method.desc.startsWith("(" + OBJECT)) {
			if (!sites.take(method.name)) return;
			method.instructions.insert(list(load(1), hook("seal", "(" + OBJECT + ")" + OBJECT),
					new VarInsnNode(Opcodes.ASTORE, 1)));
		} else if ((method.name.equals("take") || method.name.equals("poll")) && method.desc.endsWith(")" + OBJECT)) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				if (instruction.getOpcode() == Opcodes.ARETURN) {
					if (!sites.take(method.name)) continue;
					method.instructions.insertBefore(instruction, hook("unseal", "(" + OBJECT + ")" + OBJECT));
				}
			}
		}
	}

	private static void delayedQueue(MethodNode method, Sites sites) {
		if (method.name.equals("offer") && method.desc.equals("(Ljava/lang/Runnable;)Z")) {
			if (sites.take("offer")) method.instructions.insert(list(load(1), hook("scheduledPut", "(" + OBJECT + ")V")));
		} else if (method.name.equals("finishPoll")) {
			if (sites.take("finishPoll")) method.instructions.insert(list(load(1), hook("scheduledTake", "(" + OBJECT + ")V")));
		} else if (method.name.equals("setIndex")) {
			if (!sites.take("setIndex")) return;
			boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
			method.instructions.insert(list(load(isStatic ? 0 : 1), new VarInsnNode(Opcodes.ILOAD, isStatic ? 1 : 2),
					hook("scheduledIndex", "(" + OBJECT + "I)V")));
		}
	}

	private static void worker(MethodNode method, Sites sites) {
		if (!method.name.equals("<init>")) return;
		for (AbstractInsnNode instruction : method.instructions.toArray()) {
			if (instruction.getOpcode() == Opcodes.INVOKESPECIAL) {
				if (sites.take("<init>")) method.instructions.insert(instruction, list(load(0), load(2),
						hook("worker", "(" + OBJECT + OBJECT + ")V")));
				return;
			}
		}
	}

	/** The local that receives getTask() in runWorker: the task bound by Worker.lock(). */
	private static int taskSlot(MethodNode method) {
		for (AbstractInsnNode instruction : method.instructions.toArray()) {
			if (instruction instanceof MethodInsnNode call && call.name.equals("getTask")) {
				for (AbstractInsnNode next = call.getNext(); next != null; next = next.getNext()) {
					if (next.getOpcode() == Opcodes.ASTORE) return ((VarInsnNode) next).var;
				}
			}
		}
		throw new IllegalStateException("runWorker task variable not found");
	}

	private static void pool(MethodNode method, Sites sites) {
		if (method.name.equals("runWorker")) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				// One owner from Worker.lock() to Worker.unlock(): beforeExecute, the task and afterExecute.
				if (instruction instanceof MethodInsnNode call && call.owner.equals(J + "ThreadPoolExecutor$Worker")
						&& call.desc.equals("()V")) {
					if (call.name.equals("lock") && sites.take("runWorker.lock")) {
						method.instructions.insert(call, list(load(taskSlot(method)), hook("enter", "(Ljava/lang/Runnable;)V")));
					} else if (call.name.equals("unlock") && sites.take("runWorker.unlock")) {
						method.instructions.insertBefore(call, hook("exit", "()V"));
					}
				}
			}
			if (sites.take("runWorker.start")) method.instructions.insert(list(load(1), hook("workerStart", "(" + OBJECT + ")V")));
		} else if (method.name.equals("getTask")) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				if (instruction instanceof MethodInsnNode call && call.owner.equals(J + "BlockingQueue")
						&& (call.name.equals("poll") || call.name.equals("take"))) {
					if (!sites.take("getTask." + call.name)) continue;
					method.instructions.insertBefore(call, hook("clearTaken", "()V"));
					// The private workQueue field, not getQueue(): no overridable application code in the worker loop.
					method.instructions.insert(call, list(new InsnNode(Opcodes.DUP), load(0),
							new FieldInsnNode(Opcodes.GETFIELD, J + "ThreadPoolExecutor", "workQueue", "L" + J + "BlockingQueue;"),
							new InsnNode(Opcodes.SWAP), hook("bind", "(" + OBJECT + OBJECT + ")V")));
				}
			}
		}
	}
}
