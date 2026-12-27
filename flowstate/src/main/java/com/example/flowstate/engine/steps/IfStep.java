package com.example.flowstate.engine.steps;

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

/** Goes one of two ways. */
@Component
public class IfStep implements Step {

	private static final List<String> PORTS = List.of("true", "false");

	@Override
	public String type() {
		return "if";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("If", "Go one way or the other", List.of(
				Field.of("when", "Condition", Kind.TEXT, true, "An expression that gives true or false.",
						"{{equals(trigger.body.status, 'paid')}}")), false, PORTS, null, false);
	}

	@Override
	public List<String> ports(Map<String, Object> config) {
		return PORTS;
	}

	@Override
	public boolean hasPlainExit() {
		return false;
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "when");
		Settings.require(config, "when");
	}

	@Override
	public StepResult run(StepContext context) {
		if (!(Template.renderTree(context.config().get("when"), context.data()) instanceof Boolean passed)) {
			throw new IllegalArgumentException("'when' must give true or false");
		}
		return StepResult.through(Boolean.toString(passed), Map.of("passed", passed));
	}
}
