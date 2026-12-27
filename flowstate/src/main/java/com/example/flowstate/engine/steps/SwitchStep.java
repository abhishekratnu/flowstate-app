package com.example.flowstate.engine.steps;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;

/** Goes the way named by a value. */
@Component
public class SwitchStep implements Step {

	private static final String DEFAULT = "default";

	@Override
	public String type() {
		return "switch";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Switch", "Choose a way by a value", List.of(
				Field.of("value", "Value", Kind.TEXT, true, "What to compare with the cases.",
						"{{trigger.body.priority}}"),
				Field.of("cases", "Cases", Kind.LIST, true,
						"One per line. Each is an exit; anything else leaves by \"default\".", "high\nlow")),
				false, List.of(DEFAULT), "cases", false);
	}

	@Override
	public List<String> ports(Map<String, Object> config) {
		var ports = new ArrayList<String>();
		if (config.get("cases") instanceof List<?> cases) {
			cases.forEach(one -> ports.add(Template.asText(one)));
		}
		ports.add(DEFAULT);
		return ports;
	}

	@Override
	public boolean hasPlainExit() {
		return false;
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "value", "cases");
		Settings.require(config, "value", "cases");
		if (!(config.get("cases") instanceof List<?> cases) || cases.isEmpty() || cases.size() > 20) {
			throw new IllegalArgumentException("'cases' must list 1 to 20 values");
		}
		var seen = new HashSet<String>();
		for (var one : cases) {
			var name = one == null ? "" : Template.asText(one);
			if (name.isBlank() || name.contains("{{") || List.of(DEFAULT, "error", "each").contains(name)) {
				throw new IllegalArgumentException("a case cannot be empty, an expression, default, error or each");
			}
			if (!seen.add(name)) {
				throw new IllegalArgumentException("case listed twice: " + name);
			}
		}
	}

	@Override
	public StepResult run(StepContext context) {
		var value = Template.asText(Template.renderTree(context.config().get("value"), context.data()));
		var port = ports(context.config()).contains(value) ? value : DEFAULT;
		return StepResult.through(port, Map.of("value", value, "case", port));
	}
}
