package com.example.flowstate.engine.steps;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;

/** Holds the run for a while. The engine does the waiting, so no worker thread sleeps. */
@Component
public class DelayStep implements Step {

	private static final Duration LONGEST = Duration.ofDays(30);

	@Override
	public String type() {
		return "delay";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Delay", "Wait before going on", List.of(
				Field.of("for", "Wait for", Kind.TEXT, true,
						"A time such as 30s, 10m, 2h or 1d, up to 30 days.", "10m")), false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "for");
		Settings.require(config, "for");
		var written = Template.asText(config.get("for"));
		if (!written.contains("{{")) {
			duration(written);
		}
	}

	@Override
	public StepResult run(StepContext context) {
		var delay = duration(Template.asText(Template.renderTree(context.config().get("for"), context.data())));
		return new StepResult(Map.of("delay", delay.toString()), false, delay);
	}

	private static Duration duration(String text) {
		Duration delay;
		try {
			delay = DurationStyle.detectAndParse(text);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("'for' must be a time such as 30s, 10m, 2h or 1d");
		}
		if (delay.isNegative() || delay.compareTo(LONGEST) > 0) {
			throw new IllegalArgumentException("'for' must be between 0 and 30 days");
		}
		return delay;
	}
}
