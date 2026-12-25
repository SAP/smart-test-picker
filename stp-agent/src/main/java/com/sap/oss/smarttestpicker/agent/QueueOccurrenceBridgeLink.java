// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.agent;

import com.sap.oss.smarttestpicker.runtime.RuntimeContextService;
import stp.qocc.bootstrap.QueueOccurrenceBridge;

import java.util.concurrent.BlockingQueue;

/**
 * The only agent class that links against the bootstrap bridge. It is first used after the bridge
 * archive has been appended to the bootstrap search path, so it resolves the bootstrap copy.
 */
final class QueueOccurrenceBridgeLink {
	private QueueOccurrenceBridgeLink() {
	}

	static void install(RuntimeContextService context) {
		String failure = System.getProperty(QueueOccurrenceSupport.PROPERTY + ".testFailActivation");
		int injected = "first".equals(failure) ? 1 : "both".equals(failure) ? 2 : 0;
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		QueueOccurrenceBridge.install(context::captureQueueOwner, (owner, task) -> {
			if (injected > 0 && calls.incrementAndGet() <= injected) {
				throw new IllegalStateException("test-injected activation failure");
			}
			if (owner == QueueOccurrenceBridge.UNKNOWN) return context.attachQueueUnknown(task);
			return context.attachQueueOwner(owner == QueueOccurrenceBridge.NONE ? null : owner, task);
		});
	}

	/** A failed activation ran a task without a proven owner: a setup ERROR makes the fragment incomplete. */
	static void reportFailures(RuntimeContextService context) {
		long failures = QueueOccurrenceBridge.activationFailures();
		if (failures > 0) context.recordUnsupportedSetup(
				com.sap.oss.smarttestpicker.runtime.SetupDiagnostic.Kind.ASYNC_SETUP_UNSUPPORTED, null,
				"queue occurrence activation failed: " + failures);
	}

	static void activate(boolean active) {
		QueueOccurrenceBridge.activate(active);
	}

	static boolean supportedQueue(BlockingQueue<?> queue) {
		return QueueOccurrenceBridge.active() && QueueOccurrenceBridge.supportedQueue(queue);
	}
}
