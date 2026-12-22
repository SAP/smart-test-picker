// SPDX-FileCopyrightText: 2024-2026 SAP SE or an SAP affiliate company and Smart Test Picker contributors
// SPDX-License-Identifier: Apache-2.0
package com.sap.oss.smarttestpicker.selector;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.sap.oss.smarttestpicker.coverage.model.CollectionStatus;
import com.sap.oss.smarttestpicker.coverage.model.SetupScope;
import com.sap.oss.smarttestpicker.coverage.model.TestContainer;
import com.sap.oss.smarttestpicker.coverage.model.TestOutcome;

/** Shared executable mandatory-test policy. Ingress and frozen change analysis run before selection. */
public final class SchemaTestSelector
{
	/** Select executable occurrences independently, including target-owned setup coverage. */
	public SelectionOutput selectExecutable(ExecutableSelectionContext context)
	{
		var map = context.map();
		var head = context.headTests();
		boolean productionChanged = !context.changedClasses().isEmpty();
		var mandatory = new TreeSet<com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity>();
		map.tests().forEach((test, coverage) -> {
			// An observed empty trace cannot prove independence from changed production code.
			boolean emptyCoverage = productionChanged && coverage.outcome() == TestOutcome.PASS
					&& coverage.collectionStatus() == CollectionStatus.COLLECTED_EMPTY;
			if (head.contains(test) && (emptyCoverage || intersects(coverage.coveredClasses(), context.changedClasses())))
				mandatory.add(test);
		});
		var containers = new java.util.HashMap<OwnedContainer,
				Set<com.sap.oss.smarttestpicker.coverage.model.ExecutableTestIdentity>>();
		for (var test : head) containers.computeIfAbsent(new OwnedContainer(test.target(), test.test().className()),
				ignored -> new TreeSet<>()).add(test);
		for (SetupScope scope : map.setupScopes()) {
			if (!intersects(scope.coveredClasses(), context.changedClasses())) continue;
			for (TestContainer container : scope.affectedContainers()) {
				var members = containers.get(new OwnedContainer(scope.owner(), container.binaryName()));
				if (members == null || members.isEmpty()) return executableFullSuite("Setup scope " + scope.id()
						+ " references absent head container " + scope.owner() + "::" + container.binaryName());
				mandatory.addAll(members);
			}
		}
		Map<String, String> unmapped = new TreeMap<>();
		map.unmapped().forEach(value -> {
			if (head.contains(value.test())) {
				mandatory.add(value.test());
				unmapped.put(value.test().toString(), value.reason().name());
			}
		});
		for (var test : head) {
			if (!map.completeness().expectedTests().contains(test)
					|| intersects(Set.of(test.test().className()), context.changedTestContainers())) mandatory.add(test);
		}
		mandatory.addAll(MethodNameAssignment.completeSelectedGroups(mandatory, head));
		SelectionOutput output = new SelectionOutput(mandatory.isEmpty() ? "NONE" : "SELECTED",
				mandatory.isEmpty() ? "No mandatory tests selected" : mandatory.size() + " mandatory test(s) selected",
				mandatory.stream().map(test -> test.test().toString()).distinct().sorted().toList(), unmapped);
		output.setSelectedExecutableTests(mandatory.stream().map(Object::toString).toList());
		output.setChangedClasses(new ArrayList<>(new TreeSet<>(context.changedClasses())));
		return output;
	}

	static SelectionOutput executableFullSuite(String reason) {
		SelectionOutput output = fullSuite(reason);
		output.setSelectedExecutableTests(List.of());
		return output;
	}

	private record OwnedContainer(com.sap.oss.smarttestpicker.coverage.model.ExecutionTarget target, String name) {}

	static boolean intersects(Set<String> coveredClasses, Set<String> changedClasses)
	{
		for (String covered : coveredClasses)
		{
			if (changedClasses.contains(covered)) return true;
			// Check enclosing class candidates, never dollar signs in package segments.
			// Literal dollars in top-level class names deliberately match conservatively.
			for (int boundary = covered.indexOf('$', covered.lastIndexOf('.') + 1);
					boundary >= 0; boundary = covered.indexOf('$', boundary + 1))
			{
				if (changedClasses.contains(covered.substring(0, boundary))) return true;
			}
		}
		return false;
	}

	private static SelectionOutput fullSuite(String reason)
	{
		return new SelectionOutput("FULL_SUITE", reason, List.of(), Map.of());
	}
}
