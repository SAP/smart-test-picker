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
		QueueOccurrenceBridge.install(context::captureQueueOwner, (owner, task) -> {
			if (owner == QueueOccurrenceBridge.UNKNOWN) return context.attachQueueUnknown(task);
			return context.attachQueueOwner(owner == QueueOccurrenceBridge.NONE ? null : owner, task);
		});
	}

	static void activate(boolean active) {
		QueueOccurrenceBridge.activate(active);
	}

	static boolean supportedQueue(BlockingQueue<?> queue) {
		return QueueOccurrenceBridge.active() && QueueOccurrenceBridge.supportedQueue(queue);
	}
}
