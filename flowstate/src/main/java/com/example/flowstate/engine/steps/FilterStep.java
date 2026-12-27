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

/** Lets the run go on only if {@code when} is true. */
@Component
public class FilterStep implements Step {

	@Override
	public String type() {
		return "filter";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Filter", "Go on only if a condition is true", List.of(
				Field.of("when", "Go on when", Kind.TEXT, true,
						"An expression that gives true or false. If false, the later steps are left out.",
						"{{equals(trigger.body.status, 'paid')}}")), false);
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
		return new StepResult(Map.of("passed", passed), !passed, null);
	}
}
