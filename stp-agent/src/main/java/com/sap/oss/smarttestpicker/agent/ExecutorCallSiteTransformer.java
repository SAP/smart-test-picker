// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.runtime.CollectorError;
import com.sap.oss.smarttestpicker.runtime.model.MethodIdentity;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.instrument.ClassFileTransformer;
import java.io.InputStream;
import java.security.ProtectionDomain;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** POC instrumentation of user-code calls through Executor and ExecutorService. */
final class ExecutorCallSiteTransformer implements ClassFileTransformer {
	private static final String HOOK = "com/sap/oss/smarttestpicker/runtime/RuntimeHooks";
	private static final Set<String> EXECUTOR_ROOTS = Set.of("java/util/concurrent/Executor",
			"java/util/concurrent/ExecutorService");
	private static final String RUNNABLE = "Ljava/lang/Runnable;";
	private static final String CALLABLE = "Ljava/util/concurrent/Callable;";
	private static final String EXECUTOR = "Ljava/util/concurrent/Executor;";
	private static final String FUTURE = "Ljava/util/concurrent/Future;";
	private static final String FORK_JOIN_TASK = "Ljava/util/concurrent/ForkJoinTask;";
	private static final String COMPLETABLE_FUTURE = "Ljava/util/concurrent/CompletableFuture;";
	private static final String SUPPLIER = "Ljava/util/function/Supplier;";
	private static final String FUNCTION = "Ljava/util/function/Function;";
	private static final String SCHEDULED_EXECUTOR = "Ljava/util/concurrent/ScheduledExecutorService;";
	private static final String SCHEDULED_FUTURE = "Ljava/util/concurrent/ScheduledFuture;";
	private static final String TIME_UNIT = "Ljava/util/concurrent/TimeUnit;";
	private final Consumer<CollectorError> errorSink;
	/** Queue occurrence experiment: decide wrapping at runtime from the actual receiver. */
	private final boolean receiverAware;

	ExecutorCallSiteTransformer(Consumer<CollectorError> errorSink) {
		this(errorSink, false);
	}

	ExecutorCallSiteTransformer(Consumer<CollectorError> errorSink, boolean receiverAware) {
		this.errorSink = errorSink;
		this.receiverAware = receiverAware;
	}

	@Override
	public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
			ProtectionDomain protectionDomain, byte[] classfileBuffer) {
		if (loader == null || className == null || classfileBuffer == null || excluded(className)) return null;
		try {
			ClassReader reader = new ClassReader(classfileBuffer);
			ClassNode node = new ClassNode(Opcodes.ASM9);
			reader.accept(node, 0);
			Hierarchy hierarchy = new Hierarchy(loader, node);
			boolean changed = false;
			for (MethodNode method : node.methods) {
				for (AbstractInsnNode instruction = method.instructions.getFirst(); instruction != null;
						instruction = instruction.getNext()) {
					if (!(instruction instanceof MethodInsnNode call)) continue;
					MethodIdentity site = new MethodIdentity(className.replace('/', '.'), method.name, method.desc);
					String forkJoinHook = forkJoinHook(call, hierarchy, site);
					if (forkJoinHook != null) {
						InsnList capture = new InsnList();
						capture.add(new InsnNode(Opcodes.DUP));
						capture.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, forkJoinHook,
								"(" + FORK_JOIN_TASK + ")V", false));
						method.instructions.insertBefore(call, capture);
						changed = true;
						continue;
					}
					InsnList threadWrapping = threadWrapping(call);
					if (threadWrapping != null) {
						method.instructions.insertBefore(call, threadWrapping);
						changed = true;
						continue;
					}
					MethodInsnNode scheduled = scheduledBridge(call, hierarchy, site);
					if (scheduled != null) {
						if (call.getOpcode() == Opcodes.INVOKESPECIAL) {
							method.instructions.insertBefore(call, scheduledSpecialWrapping(method, call, receiverAware));
							changed = true;
							continue;
						}
						call.setOpcode(Opcodes.INVOKESTATIC);
						call.owner = scheduled.owner;
						call.name = scheduled.name;
						call.desc = scheduled.desc;
						call.itf = false;
						changed = true;
						continue;
					}
					InsnList completableFutureWrapping = completableFutureWrapping(call);
					if (completableFutureWrapping != null) {
						method.instructions.insertBefore(call, completableFutureWrapping);
						changed = true;
						continue;
					}
					if (!executorShape(call)) continue;
					Resolution resolution = hierarchy.executor(call.owner);
					if (resolution == Resolution.UNKNOWN) {
						errorSink.accept(CollectorError.site("executor-attribution-incomplete:" + className.replace('/', '.') + ":"
								+ call.owner.replace('/', '.') + "." + call.name + call.desc, site));
						continue;
					}
					if (resolution != Resolution.YES) continue;
					InsnList wrapping = receiverAware ? receiverWrapping(method, call) : wrapping(call);
					if (wrapping != null) {
						method.instructions.insertBefore(call, wrapping);
						changed = true;
					}
				}
			}
			if (!changed) return null;
			ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
			node.accept(writer);
			return writer.toByteArray();
		} catch (Throwable failure) {
			errorSink.accept(CollectorError.fatal("executor-propagation-error:" + className.replace('/', '.') + ":"
					+ failure.getClass().getName()));
			return null;
		}
	}

	private String forkJoinHook(MethodInsnNode call, Hierarchy hierarchy, MethodIdentity site) {
		if (call.getOpcode() == Opcodes.INVOKESTATIC) return null;
		boolean task = (call.name.equals("fork") && call.desc.equals("()" + FORK_JOIN_TASK))
				|| (call.name.equals("invoke") && call.desc.equals("()Ljava/lang/Object;"))
				|| (call.name.equals("reinitialize") && call.desc.equals("()V"));
		boolean pool = (call.name.equals("execute") && call.desc.equals("(" + FORK_JOIN_TASK + ")V"))
				|| (call.name.equals("submit") && call.desc.equals("(" + FORK_JOIN_TASK + ")" + FORK_JOIN_TASK))
				|| (call.name.equals("invoke") && call.desc.equals("(" + FORK_JOIN_TASK + ")Ljava/lang/Object;"));
		if (!task && !pool) return null;
		Resolution resolution = task ? hierarchy.forkJoinTask(call.owner)
				: hierarchy.subtype(call.owner, "java/util/concurrent/ForkJoinPool", new HashSet<>());
		if (resolution == Resolution.UNKNOWN) errorSink.accept(CollectorError.site("forkjoin-attribution-incomplete:"
				+ call.owner + "." + call.name + call.desc, site));
		return resolution == Resolution.YES ? (call.name.equals("reinitialize")
				? "reinitializeForkJoin" : "captureForkJoin") : null;
	}

	private MethodInsnNode scheduledBridge(MethodInsnNode call, Hierarchy hierarchy, MethodIdentity site) {
		String bridgeDescriptor;
		if (call.name.equals("schedule") && call.desc.equals("(" + RUNNABLE + "J" + TIME_UNIT + ")" + SCHEDULED_FUTURE)) {
			bridgeDescriptor = "(" + SCHEDULED_EXECUTOR + RUNNABLE + "J" + TIME_UNIT + ")" + SCHEDULED_FUTURE;
		} else if (call.name.equals("schedule") && call.desc.equals("(" + CALLABLE + "J" + TIME_UNIT + ")" + SCHEDULED_FUTURE)) {
			bridgeDescriptor = "(" + SCHEDULED_EXECUTOR + CALLABLE + "J" + TIME_UNIT + ")" + SCHEDULED_FUTURE;
		} else if ((call.name.equals("scheduleAtFixedRate") || call.name.equals("scheduleWithFixedDelay"))
				&& call.desc.equals("(" + RUNNABLE + "JJ" + TIME_UNIT + ")" + SCHEDULED_FUTURE)) {
			bridgeDescriptor = "(" + SCHEDULED_EXECUTOR + RUNNABLE + "JJ" + TIME_UNIT + ")" + SCHEDULED_FUTURE;
		} else return null;
		Resolution resolution = hierarchy.scheduledExecutor(call.owner);
		if (resolution == Resolution.UNKNOWN) errorSink.accept(CollectorError.site("scheduled-executor-attribution-incomplete:"
				+ call.owner.replace('/', '.') + "." + call.name + call.desc, site));
		if (resolution != Resolution.YES) return null;
		return new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, call.name, bridgeDescriptor, false);
	}

	private static InsnList scheduledSpecialWrapping(MethodNode method, MethodInsnNode call, boolean receiverAware) {
		// A virtual bridge would re-enter an override on the same receiver. Keep special dispatch
		// intact and wrap only the task, spilling the trailing arguments in reverse stack order.
		boolean periodic = !call.name.equals("schedule");
		String task = call.desc.startsWith("(" + CALLABLE) ? CALLABLE : RUNNABLE;
		int unitSlot = method.maxLocals;
		int delaySlot = unitSlot + 1;
		int intervalSlot = delaySlot + 2;
		method.maxLocals += periodic ? 5 : 3;
		InsnList wrapping = new InsnList();
		wrapping.add(new VarInsnNode(Opcodes.ASTORE, unitSlot));
		if (periodic) wrapping.add(new VarInsnNode(Opcodes.LSTORE, intervalSlot));
		wrapping.add(new VarInsnNode(Opcodes.LSTORE, delaySlot));
		if (receiverAware) wrapping.add(receiverAwareTask(task));
		else wrapping.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "wrap", "(" + task + ")" + task, false));
		wrapping.add(new VarInsnNode(Opcodes.LLOAD, delaySlot));
		if (periodic) wrapping.add(new VarInsnNode(Opcodes.LLOAD, intervalSlot));
		wrapping.add(new VarInsnNode(Opcodes.ALOAD, unitSlot));
		return wrapping;
	}

	private static InsnList threadWrapping(MethodInsnNode call) {
		boolean direct = call.owner.equals("java/lang/Thread") && call.name.equals("<init>")
				&& (call.desc.equals("(" + RUNNABLE + ")V") || call.desc.equals("(Ljava/lang/ThreadGroup;" + RUNNABLE + ")V"));
		boolean beforeReference = call.owner.equals("java/lang/Thread") && call.name.equals("<init>")
				&& (call.desc.equals("(" + RUNNABLE + "Ljava/lang/String;)V")
				|| call.desc.equals("(Ljava/lang/ThreadGroup;" + RUNNABLE + "Ljava/lang/String;)V"));
		boolean virtual = call.name.equals("startVirtualThread") && call.owner.equals("java/lang/Thread")
				&& call.desc.equals("(" + RUNNABLE + ")Ljava/lang/Thread;");
		boolean virtualBuilder = call.name.equals("start") && call.owner.startsWith("java/lang/Thread$Builder")
				&& call.desc.equals("(" + RUNNABLE + ")Ljava/lang/Thread;");
		if (!direct && !beforeReference && !virtual && !virtualBuilder) return null;
		InsnList result = new InsnList();
		if (beforeReference) result.add(new InsnNode(Opcodes.SWAP));
		result.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "wrap", "(" + RUNNABLE + ")" + RUNNABLE, false));
		if (beforeReference) result.add(new InsnNode(Opcodes.SWAP));
		return result;
	}

	private static boolean executorShape(MethodInsnNode call) {
		return (call.name.equals("execute") && call.desc.equals("(" + RUNNABLE + ")V"))
				|| (call.name.equals("submit") && (call.desc.equals("(" + RUNNABLE + ")" + FUTURE)
				|| call.desc.equals("(" + RUNNABLE + "Ljava/lang/Object;)" + FUTURE)
				|| call.desc.equals("(" + CALLABLE + ")" + FUTURE)
				|| call.desc.equals("(" + RUNNABLE + ")" + FORK_JOIN_TASK)
				|| call.desc.equals("(" + RUNNABLE + "Ljava/lang/Object;)" + FORK_JOIN_TASK)
				|| call.desc.equals("(" + CALLABLE + ")" + FORK_JOIN_TASK)));
	}

	private static InsnList wrapping(MethodInsnNode call) {
		InsnList result = new InsnList();
		if ((call.name.equals("execute") || call.name.equals("submit")) && call.desc.startsWith("(" + RUNNABLE)) {
			if (twoArgumentRunnable(call.desc)) result.add(new InsnNode(Opcodes.SWAP));
			result.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "wrap",
					"(" + RUNNABLE + ")" + RUNNABLE, false));
			if (twoArgumentRunnable(call.desc)) result.add(new InsnNode(Opcodes.SWAP));
			return result;
		}
		if (call.name.equals("submit") && call.desc.startsWith("(" + CALLABLE)) {
			result.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "wrap",
					"(" + CALLABLE + ")" + CALLABLE, false));
			return result;
		}
		return null;
	}

	/**
	 * Stack [receiver, task (, value)] becomes [receiver, task' (, value)] where task' is the original
	 * task for receivers covered by queue occurrence context and the existing wrapper otherwise.
	 */
	private static InsnList receiverWrapping(MethodNode method, MethodInsnNode call) {
		boolean runnable = (call.name.equals("execute") || call.name.equals("submit")) && call.desc.startsWith("(" + RUNNABLE);
		boolean callable = call.name.equals("submit") && call.desc.startsWith("(" + CALLABLE);
		if (!runnable && !callable) return null;
		InsnList result = new InsnList();
		boolean value = twoArgumentRunnable(call.desc);
		int slot = method.maxLocals;
		if (value) {
			method.maxLocals += 1;
			result.add(new VarInsnNode(Opcodes.ASTORE, slot));
		}
		result.add(receiverAwareTask(runnable ? RUNNABLE : CALLABLE));
		if (value) result.add(new VarInsnNode(Opcodes.ALOAD, slot));
		return result;
	}

	private static InsnList receiverAwareTask(String task) {
		InsnList result = new InsnList();
		result.add(new InsnNode(Opcodes.DUP2));
		result.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "wrapFor",
				"(Ljava/lang/Object;" + task + ")" + task, false));
		result.add(new InsnNode(Opcodes.SWAP));
		result.add(new InsnNode(Opcodes.POP));
		return result;
	}

	private static boolean twoArgumentRunnable(String descriptor) {
		return descriptor.equals("(" + RUNNABLE + "Ljava/lang/Object;)" + FUTURE)
				|| descriptor.equals("(" + RUNNABLE + "Ljava/lang/Object;)" + FORK_JOIN_TASK);
	}

	private static InsnList completableFutureWrapping(MethodInsnNode call) {
		if (!call.owner.equals("java/util/concurrent/CompletableFuture")) return null;
		String argument;
		if (call.name.equals("runAsync") && (call.desc.equals("(" + RUNNABLE + ")" + COMPLETABLE_FUTURE)
				|| call.desc.equals("(" + RUNNABLE + EXECUTOR + ")" + COMPLETABLE_FUTURE))) {
			argument = RUNNABLE;
		} else if (call.name.equals("supplyAsync") && (call.desc.equals("(" + SUPPLIER + ")" + COMPLETABLE_FUTURE)
				|| call.desc.equals("(" + SUPPLIER + EXECUTOR + ")" + COMPLETABLE_FUTURE))) {
			argument = SUPPLIER;
		} else if (call.name.equals("thenRunAsync") && (call.desc.equals("(" + RUNNABLE + ")" + COMPLETABLE_FUTURE)
				|| call.desc.equals("(" + RUNNABLE + EXECUTOR + ")" + COMPLETABLE_FUTURE))) {
			argument = RUNNABLE;
		} else if (call.name.equals("thenApplyAsync") && (call.desc.equals("(" + FUNCTION + ")" + COMPLETABLE_FUTURE)
				|| call.desc.equals("(" + FUNCTION + EXECUTOR + ")" + COMPLETABLE_FUTURE))) {
			argument = FUNCTION;
		} else {
			return null;
		}

		InsnList result = new InsnList();
		boolean explicitExecutor = call.desc.contains(EXECUTOR);
		if (explicitExecutor) result.add(new InsnNode(Opcodes.SWAP));
		String hookMethod = argument.equals(SUPPLIER) ? "wrapSupplier"
				: argument.equals(FUNCTION) ? "wrapFunction" : "wrap";
		result.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, hookMethod,
				"(" + argument + ")" + argument, false));
		if (explicitExecutor) result.add(new InsnNode(Opcodes.SWAP));
		return result;
	}

	static boolean excluded(String name) {
		return name.startsWith("java/") || name.startsWith("jdk/") || name.startsWith("sun/")
				|| name.startsWith("org/gradle/")
				|| name.startsWith("com/sap/oss/smarttestpicker/") || name.startsWith("org/objectweb/asm/")
				|| name.startsWith("com/sap/oss/smarttestpicker/internal/asm/");
	}

	enum Resolution { YES, NO, UNKNOWN }

	/** Resolves class-file hierarchy metadata without loading or initializing application classes. */
	static final class Hierarchy {
		private final ClassLoader loader;
		private final ClassNode current;

		Hierarchy(ClassLoader loader, ClassNode current) {
			this.loader = loader;
			this.current = current;
		}

		private Resolution executor(String owner) {
			return executor(owner, new HashSet<>());
		}

		private Resolution scheduledExecutor(String owner) {
			return subtype(owner, "java/util/concurrent/ScheduledExecutorService", new HashSet<>());
		}

		Resolution forkJoinTask(String owner) {
			return subtype(owner, "java/util/concurrent/ForkJoinTask", new HashSet<>());
		}

		Resolution subtype(String owner, String root, Set<String> visited) {
			if (owner.equals(root)) return Resolution.YES;
			if (!visited.add(owner) || owner.equals("java/lang/Object")) return Resolution.NO;
			try {
				ClassReader reader;
				if (owner.equals(current.name)) return subtypeParents(current.superName, current.interfaces, root, visited);
				try (InputStream bytes = loader.getResourceAsStream(owner + ".class")) {
					if (bytes == null) return Resolution.UNKNOWN;
					reader = new ClassReader(bytes);
				}
				return subtypeParents(reader.getSuperName(), java.util.Arrays.asList(reader.getInterfaces()), root, visited);
			} catch (Throwable ignored) { return Resolution.UNKNOWN; }
		}

		private Resolution subtypeParents(String superclass, java.util.List<String> interfaces, String root,
				Set<String> visited) {
			boolean unknown = false;
			for (String parent : interfaces) {
				Resolution result = subtype(parent, root, visited);
				if (result == Resolution.YES) return result;
				unknown |= result == Resolution.UNKNOWN;
			}
			if (superclass != null) {
				Resolution result = subtype(superclass, root, visited);
				if (result == Resolution.YES) return result;
				unknown |= result == Resolution.UNKNOWN;
			}
			return unknown ? Resolution.UNKNOWN : Resolution.NO;
		}

		private Resolution executor(String owner, Set<String> visited) {
			if (EXECUTOR_ROOTS.contains(owner)) return Resolution.YES;
			if (!visited.add(owner) || owner.equals("java/lang/Object")) return Resolution.NO;
			ClassReader reader;
			try {
				if (owner.equals(current.name)) return parents(current.superName, current.interfaces, visited);
				try (InputStream bytes = loader.getResourceAsStream(owner + ".class")) {
					if (bytes == null) return Resolution.UNKNOWN;
					reader = new ClassReader(bytes);
				}
				return parents(reader.getSuperName(), java.util.Arrays.asList(reader.getInterfaces()), visited);
			} catch (Throwable ignored) {
				return Resolution.UNKNOWN;
			}
		}

		private Resolution parents(String superclass, java.util.List<String> interfaces, Set<String> visited) {
			boolean unknown = false;
			for (String parent : interfaces) {
				Resolution result = executor(parent, visited);
				if (result == Resolution.YES) return result;
				unknown |= result == Resolution.UNKNOWN;
			}
			if (superclass != null) {
				Resolution result = executor(superclass, visited);
				if (result == Resolution.YES) return result;
				unknown |= result == Resolution.UNKNOWN;
			}
			return unknown ? Resolution.UNKNOWN : Resolution.NO;
		}
	}
}
