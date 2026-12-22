// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.instrumented;

/** Distinct production markers called only by a reused scheduler worker. */
public final class ScheduledWorker {
	private ScheduledWorker() { }
	public static int first() { return 101; }
	public static int second() { return 202; }
}
