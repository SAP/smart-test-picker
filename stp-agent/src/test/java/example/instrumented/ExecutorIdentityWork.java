// SPDX-FileCopyrightText: 2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package example.instrumented;

/** Direct coverage cannot substitute for either worker-only marker. */
public final class ExecutorIdentityWork {
	private ExecutorIdentityWork() { }
	public static int direct() { return 1; }
	public static int first() { return 101; }
	public static int second() { return 202; }
}
