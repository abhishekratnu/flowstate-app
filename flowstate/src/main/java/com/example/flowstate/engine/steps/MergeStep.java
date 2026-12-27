package com.example.flowstate.engine.steps;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepResult;

/** Brings branches back together. It runs once every branch is over, if any of them reached it. */
@Component
public class MergeStep implements Step {

	@Override
	public String type() {
		return "merge";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Merge", "Bring branches back together", List.of(), false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config);
	}

	@Override
	public StepResult run(StepContext context) {
		return StepResult.of(context.inputs());
	}
}
