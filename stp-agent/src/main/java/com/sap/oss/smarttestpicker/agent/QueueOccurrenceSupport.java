// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.runtime.RuntimeContextService;
import com.sap.oss.smarttestpicker.runtime.RuntimeHooks;

import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Predicate;
import java.util.jar.JarFile;

/**
 * Opt-in queue occurrence context ({@code -Dstp.executor.queueOccurrence=true}). Off by default.
 * When every required JDK hook is active, call sites pass the original task to stock pools with a
 * supported queue; every other receiver keeps the existing call-site wrapping.
 */
final class QueueOccurrenceSupport {
	static final String PROPERTY = "stp.executor.queueOccurrence";
	private static final String BRIDGE = "stp.qocc.bootstrap.QueueOccurrenceBridge";
	private static final String DELEGATE = "java.util.concurrent.Executors$DelegatedExecutorService";
	private static Field delegate;
	private static Field workQueue;

	private QueueOccurrenceSupport() {
	}

	private static volatile boolean installed;

	/** Before any snapshot. Links the bridge only when the mechanism was installed. */
	static void reportFailures(RuntimeContextService context) {
		if (installed) QueueOccurrenceBridgeLink.reportFailures(context);
	}

	/** Properties that exist only for the agent's own tests. */
	static final List<String> TEST_PROPERTIES = List.of(".testSkipHook", ".testDropSite", ".testForceNoWrap",
			".testFailActivation");

	/** One warning line when any test-only property is set. Without the feature flag they are not read. */
	static void warnTestProperties(boolean enabled) {
		List<String> set = new ArrayList<>();
		for (String suffix : TEST_PROPERTIES) if (System.getProperty(PROPERTY + suffix) != null) set.add(PROPERTY + suffix);
		if (set.isEmpty()) return;
		System.err.println("[stp-queue-occurrence] WARNING test-only properties set: " + set + (enabled
				? "; they deliberately break collection and must not be used for real coverage maps"
				: "; ignored because " + PROPERTY + " is not true"));
	}

	static boolean enabled() {
		return Boolean.getBoolean(PROPERTY);
	}

	static void install(Instrumentation instrumentation, RuntimeContextService context) throws Exception {
		Path jar = Files.createTempFile("stp-queue-occurrence-bridge", ".jar");
		jar.toFile().deleteOnExit();
		try (InputStream bytes = QueueOccurrenceSupport.class.getResourceAsStream("/stp-queue-occurrence/bridge.bin")) {
			if (bytes == null) throw new IllegalStateException("queue occurrence bridge resource is missing");
			Files.copy(bytes, jar, StandardCopyOption.REPLACE_EXISTING);
		}
		// The JDK keeps only the archive path (JDK 17 and 21: jarfile.getName()), so the handle can be closed.
		try (JarFile archive = new JarFile(jar.toFile())) {
			instrumentation.appendToBootstrapClassLoaderSearch(archive);
		}
		Class<?> bridge = Class.forName(BRIDGE, true, null);
		Module base = Object.class.getModule();
		instrumentation.redefineModule(base, Set.of(bridge.getModule()), Map.of(),
				Map.of("java.util.concurrent", Set.of(QueueOccurrenceSupport.class.getModule())), Set.of(), Map.of());
		delegate = Class.forName(DELEGATE, false, null).getDeclaredField("e");
		delegate.setAccessible(true);
		workQueue = ThreadPoolExecutor.class.getDeclaredField("workQueue");
		workQueue.setAccessible(true);

		boolean preload = Boolean.getBoolean(PROPERTY + ".preload");
		// Loaded for their side effect only: the retransformation path below.
		if (preload) for (String type : QueueOccurrenceTransformer.REQUIRED.keySet()) load(type, true);
		Set<String> loaded = new HashSet<>();
		for (Class<?> type : instrumentation.getAllLoadedClasses()) {
			String internal = type.getName().replace('.', '/');
			if (QueueOccurrenceTransformer.REQUIRED.containsKey(internal)) loaded.add(internal);
		}
		String skipped = System.getProperty(PROPERTY + ".testSkipHook");
		QueueOccurrenceTransformer transformer = new QueueOccurrenceTransformer(skipped,
				System.getProperty(PROPERTY + ".testDropSite"));
		instrumentation.addTransformer(transformer, true);
		List<Class<?>> retransform = new ArrayList<>();
		for (String type : QueueOccurrenceTransformer.REQUIRED.keySet()) {
			Class<?> loadedType = load(type, true);
			if (!transformer.seen(type)) retransform.add(loadedType);
		}
		if (!retransform.isEmpty()) instrumentation.retransformClasses(retransform.toArray(Class<?>[]::new));

		Map<String, Set<String>> missing = transformer.missing();
		boolean simulatedGap = skipped != null;
		boolean complete = missing.isEmpty() || simulatedGap;
		QueueOccurrenceBridgeLink.install(context);
		QueueOccurrenceBridgeLink.activate(complete);
		installed = true;
		if (complete) {
			Predicate<Object> direct = Boolean.getBoolean(PROPERTY + ".testForceNoWrap") ? receiver -> true
					: QueueOccurrenceSupport::stockReceiver;
			RuntimeHooks.installDirectReceiverPolicy(direct);
		}
		System.err.println("[stp-queue-occurrence] hooks=" + (complete ? "active" : "inactive")
				+ " loadedBefore=" + (loaded.size() == QueueOccurrenceTransformer.REQUIRED.size())
				+ " loaded=" + new java.util.TreeSet<>(loaded) + " retransformed=" + retransform.size()
				+ " missing=" + missing + " found=" + transformer.found() + (simulatedGap ? " testSkipHook=" + skipped : "")
				+ " bridgeLoader=" + bridge.getClassLoader());
	}

	private static Class<?> load(String internalName, boolean initialize) throws ClassNotFoundException {
		return Class.forName(internalName.replace('/', '.'), initialize, null);
	}

	/**
	 * Unwraps Executors delegates; true for a ThreadPoolExecutor whose queue family is fully hooked.
	 * Reads private fields only: no overridable application method runs on a submission.
	 */
	static boolean stockReceiver(Object receiver) {
		try {
			Object current = receiver;
			for (int depth = 0; depth < 8 && delegate != null && delegate.getDeclaringClass().isInstance(current); depth++) {
				current = delegate.get(current);
			}
			return current instanceof ThreadPoolExecutor pool
					&& QueueOccurrenceBridgeLink.supportedQueue((java.util.concurrent.BlockingQueue<?>) workQueue.get(pool));
		} catch (Throwable failure) {
			return false;
		}
	}
}
