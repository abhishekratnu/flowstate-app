package com.example.flowstate.engine;

import java.util.Map;
import java.util.function.Function;

/**
 * What a step is given.
 *
 * @param config the step's settings, with expressions unrendered
 * @param data what expressions can read, by the first part of their path
 * @param inputs by node ID, the results of the steps with an arrow into this one that was followed
 */
public record StepContext(String workflow, long runId, String nodeId, byte[] triggerBody,
		Map<String, Object> config, Function<String, Object> data, Map<String, Object> inputs) {

	public StepContext(String workflow, long runId, String nodeId, byte[] triggerBody, Map<String, Object> config,
			Function<String, Object> data) {
		this(workflow, runId, nodeId, triggerBody, config, data, Map.of());
	}
}
