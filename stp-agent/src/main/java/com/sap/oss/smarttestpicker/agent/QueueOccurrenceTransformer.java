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
			J + "ThreadPoolExecutor", Set.of("runWorker.run", "runWorker.start", "getTask.poll", "getTask.take"));

	private final String skipped;
	private final Map<String, Set<String>> installed = new ConcurrentHashMap<>();

	QueueOccurrenceTransformer(String skipped) {
		this.skipped = skipped == null || skipped.isBlank() ? null : skipped;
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
			Set<String> sites = new TreeSet<>();
			String simple = name.substring(J.length());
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
			installed.put(name, Set.copyOf(sites));
			if (sites.isEmpty()) return null;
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

	private static void arrayQueue(String owner, MethodNode method, Set<String> sites) {
		FieldInsnNode items = new FieldInsnNode(Opcodes.GETFIELD, owner, "items", OBJECTS);
		switch (method.name) {
			case "enqueue" -> {
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "putIndex", "I"), load(1),
						hook("abqPut", "(" + OBJECTS + "I" + OBJECT + ")V")));
				sites.add("enqueue");
			}
			case "dequeue" -> {
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "takeIndex", "I"),
						hook("abqTake", "(" + OBJECTS + "I)V")));
				sites.add("dequeue");
			}
			case "removeAt" -> {
				method.instructions.insert(list(load(0), items, load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "takeIndex", "I"), load(0),
						new FieldInsnNode(Opcodes.GETFIELD, owner, "putIndex", "I"), new VarInsnNode(Opcodes.ILOAD, 1),
						hook("abqRemoveAt", "(" + OBJECTS + "III)V")));
				sites.add("removeAt");
			}
			case "bulkRemoveModified" -> {
				for (AbstractInsnNode instruction : method.instructions.toArray()) {
					if (instruction.getOpcode() == Opcodes.AALOAD && instruction.getNext() != null
							&& instruction.getNext().getOpcode() == Opcodes.AASTORE) {
						method.instructions.remove(instruction.getNext());
						method.instructions.set(instruction, hook("abqMove", "(" + OBJECTS + "I" + OBJECTS + "I)V"));
						sites.add("bulkRemoveModified");
					}
				}
			}
			case "circularClear", "drainTo" -> {
				for (AbstractInsnNode instruction : method.instructions.toArray()) {
					if (instruction.getOpcode() == Opcodes.AASTORE) {
						method.instructions.set(instruction, hook("abqStore", "(" + OBJECTS + "I" + OBJECT + ")V"));
						sites.add(method.name);
					}
				}
			}
			default -> { }
		}
	}

	private static void linkedQueue(String owner, MethodNode method, Set<String> sites) {
		String node = owner + "$Node";
		if (method.name.equals("enqueue")) {
			method.instructions.insert(list(load(1), load(1), new FieldInsnNode(Opcodes.GETFIELD, node, "item", OBJECT),
					hook("nodePut", "(" + OBJECT + OBJECT + ")V")));
			sites.add("enqueue");
		} else if (method.name.equals("dequeue")) {
			InsnList prefix = new InsnList();
			for (int i = 0; i < 2; i++) {
				prefix.add(load(0));
				prefix.add(new FieldInsnNode(Opcodes.GETFIELD, owner, "head", "L" + node + ";"));
				prefix.add(new FieldInsnNode(Opcodes.GETFIELD, node, "next", "L" + node + ";"));
			}
			prefix.add(new FieldInsnNode(Opcodes.GETFIELD, node, "item", OBJECT));
			prefix.add(hook("nodeTake", "(" + OBJECT + OBJECT + ")V"));
			method.instructions.insert(prefix);
			sites.add("dequeue");
		}
	}

	private static void synchronousQueue(MethodNode method, Set<String> sites) {
		if ((method.access & Opcodes.ACC_PUBLIC) == 0) return;
		if ((method.name.equals("put") || method.name.equals("offer")) && method.desc.startsWith("(" + OBJECT)) {
			method.instructions.insert(list(load(1), hook("seal", "(" + OBJECT + ")" + OBJECT),
					new VarInsnNode(Opcodes.ASTORE, 1)));
			sites.add(method.name);
		} else if ((method.name.equals("take") || method.name.equals("poll")) && method.desc.endsWith(")" + OBJECT)) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				if (instruction.getOpcode() == Opcodes.ARETURN) {
					method.instructions.insertBefore(instruction, hook("unseal", "(" + OBJECT + ")" + OBJECT));
					sites.add(method.name);
				}
			}
		}
	}

	private static void delayedQueue(MethodNode method, Set<String> sites) {
		if (method.name.equals("offer") && method.desc.equals("(Ljava/lang/Runnable;)Z")) {
			method.instructions.insert(list(load(1), hook("scheduledPut", "(" + OBJECT + ")V")));
			sites.add("offer");
		} else if (method.name.equals("finishPoll")) {
			method.instructions.insert(list(load(1), hook("scheduledTake", "(" + OBJECT + ")V")));
			sites.add("finishPoll");
		} else if (method.name.equals("setIndex")) {
			boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
			method.instructions.insert(list(load(isStatic ? 0 : 1), new VarInsnNode(Opcodes.ILOAD, isStatic ? 1 : 2),
					hook("scheduledIndex", "(" + OBJECT + "I)V")));
			sites.add("setIndex");
		}
	}

	private static void worker(MethodNode method, Set<String> sites) {
		if (!method.name.equals("<init>")) return;
		for (AbstractInsnNode instruction : method.instructions.toArray()) {
			if (instruction.getOpcode() == Opcodes.INVOKESPECIAL) {
				method.instructions.insert(instruction, list(load(0), load(2), hook("worker", "(" + OBJECT + OBJECT + ")V")));
				sites.add("<init>");
				return;
			}
		}
	}

	private static void pool(MethodNode method, Set<String> sites) {
		if (method.name.equals("runWorker")) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				if (instruction instanceof MethodInsnNode call && call.owner.equals("java/lang/Runnable")
						&& call.name.equals("run") && call.desc.equals("()V")) {
					method.instructions.set(call, hook("run", "(Ljava/lang/Runnable;)V"));
					sites.add("runWorker.run");
				}
			}
			method.instructions.insert(list(load(1), hook("workerStart", "(" + OBJECT + ")V")));
			sites.add("runWorker.start");
		} else if (method.name.equals("getTask")) {
			for (AbstractInsnNode instruction : method.instructions.toArray()) {
				if (instruction instanceof MethodInsnNode call && call.owner.equals(J + "BlockingQueue")
						&& (call.name.equals("poll") || call.name.equals("take"))) {
					method.instructions.insertBefore(call, hook("clearTaken", "()V"));
					// The private workQueue field, not getQueue(): no overridable application code in the worker loop.
					method.instructions.insert(call, list(new InsnNode(Opcodes.DUP), load(0),
							new FieldInsnNode(Opcodes.GETFIELD, J + "ThreadPoolExecutor", "workQueue", "L" + J + "BlockingQueue;"),
							new InsnNode(Opcodes.SWAP), hook("bind", "(" + OBJECT + OBJECT + ")V")));
					sites.add("getTask." + call.name);
				}
			}
		}
	}
}
