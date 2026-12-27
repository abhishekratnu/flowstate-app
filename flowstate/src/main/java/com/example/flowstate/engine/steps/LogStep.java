package com.example.flowstate.engine.steps;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;

/** Writes a line to the application log. The payload is in it only if the message asks for it. */
@Component
public class LogStep implements Step {

	private static final Logger LOG = LoggerFactory.getLogger(LogStep.class);

	@Override
	public String type() {
		return "log";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Log", "Write a line to the application log", List.of(
				Field.of("message", "Message", Kind.LONG_TEXT, false,
						"Left empty, it logs only the size of the event.", "Order from {{trigger.body.name}}")), false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "message");
	}

	@Override
	public StepResult run(StepContext context) {
		var configured = context.config().get("message");
		var message = configured == null
				? "event of %d bytes".formatted(context.triggerBody().length)
				: Template.asText(Template.renderTree(configured, context.data()));
		// one line, so that data cannot pass itself off as another log entry
		LOG.info("workflow '{}', run {}, {}: {}", context.workflow(), context.runId(), context.nodeId(),
				message.replaceAll("\\R", " "));
		return StepResult.of(Map.of("message", message));
	}
}
