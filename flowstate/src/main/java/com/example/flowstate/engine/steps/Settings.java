package com.example.flowstate.engine.steps;

import java.util.Map;
import java.util.Set;

/** Checks on a step's settings. */
final class Settings {

	private Settings() {
	}

	static void only(Map<String, Object> config, String... allowed) {
		var names = Set.of(allowed);
		config.keySet().stream().filter(key -> !names.contains(key)).findFirst().ifPresent(key -> {
			throw new IllegalArgumentException("unknown setting " + key);
		});
	}

	static void require(Map<String, Object> config, String... needed) {
		for (var name : needed) {
			if (config.get(name) == null) {
				throw new IllegalArgumentException("needs the setting '" + name + "'");
			}
		}
	}
}
