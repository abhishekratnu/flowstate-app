package com.example.flowstate.engine.steps;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;

/** Builds new data: its settings, rendered, are its output. */
@Component
public class SetStep implements Step {

	@Override
	public String type() {
		return "set";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Set data", "Build values for later steps to use", List.of(), true);
	}

	@Override
	public void validate(Map<String, Object> config) {
		if (config.isEmpty()) {
			throw new IllegalArgumentException("needs at least one value to set");
		}
	}

	@Override
	public StepResult run(StepContext context) {
		return StepResult.of(Template.renderTree(context.config(), context.data()));
	}
}
