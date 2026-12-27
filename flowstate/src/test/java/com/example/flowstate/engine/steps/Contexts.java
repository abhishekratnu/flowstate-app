package com.example.flowstate.engine.steps;

import java.util.Map;

import com.example.flowstate.engine.StepContext;

/** What a step would be given for an event with this body. */
final class Contexts {

	private Contexts() {
	}

	static StepContext context(Map<String, Object> config, Map<String, Object> body) {
		return context(config, body, Map.of());
	}

	static StepContext context(Map<String, Object> config, Map<String, Object> body, Map<String, Object> secrets) {
		Map<String, Object> data = Map.of("trigger", Map.of("body", body), "secret", secrets);
		return new StepContext("test", 1, "step1", new byte[0], config, data::get);
	}
}
