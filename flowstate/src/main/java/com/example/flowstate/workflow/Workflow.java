package com.example.flowstate.workflow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A stored workflow at its current version: one trigger and the graph of steps after it.
 *
 * @param onFailure the workflow to start when a run of this one is parked, or null
 */
public record Workflow(long id, String name, String hookId, String connector, String secretEnv, boolean enabled,
		int version, Graph graph, Long onFailure, Trigger trigger) {

	public Workflow {
		trigger = trigger == null ? Trigger.WEBHOOK : trigger;
	}

	public Workflow(long id, String name, String hookId, String connector, String secretEnv, boolean enabled,
			int version, Graph graph, Long onFailure) {
		this(id, name, hookId, connector, secretEnv, enabled, version, graph, onFailure, null);
	}

	public Workflow(long id, String name, String hookId, String connector, String secretEnv, boolean enabled,
			int version, Graph graph) {
		this(id, name, hookId, connector, secretEnv, enabled, version, graph, null, null);
	}

	/**
	 * A step as written in a workflow file.
	 *
	 * @param id how later steps refer to this one; left out, it is step1, step2 and so on
	 * @param with the step's settings
	 */
	public record Step(String id, String type, Map<String, Object> with, Graph.Position position) {

		public Step {
			// not Map.copyOf, which refuses the nulls YAML allows
			with = with == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(with));
		}

		public Step(String id, String type, Map<String, Object> with) {
			this(id, type, with, null);
		}

		public Step(String type) {
			this(null, type, null, null);
		}
	}
}
