package com.example.flowstate.engine.steps;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Await;
import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;

/** Holds the run until a matching event arrives, or a deadline passes. The engine does the waiting. */
@Component
public class WaitStep implements Step {

	private static final Duration LONGEST = Duration.ofDays(30);
	private static final Pattern FIELD = Pattern.compile("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*");
	private static final List<String> EXITS = List.of("received", "timeout");

	@Override
	public String type() {
		return "wait";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Wait for event", "Pause until a matching event arrives", List.of(
				Field.of("address", "Address to send the event to", Kind.ADDRESS, false, "", ""),
				Field.of("secret-env", "Signing secret", Kind.WEBHOOK_SECRET, true,
						"The sender signs its events with this.", ""),
				Field.of("match", "Field in the event", Kind.TEXT, true, "Such as order_id or data.order.id.",
						"data.order_id"),
				Field.of("equals", "Must equal", Kind.TEXT, true, "A value from this run.",
						"{{trigger.body.order_id}}"),
				Field.of("timeout", "Give up after", Kind.TEXT, true, "A time such as 30m, 2h or 3d, up to 30 days.",
						"3d")),
				false, EXITS, null, false);
	}

	@Override
	public List<String> ports(Map<String, Object> config) {
		return EXITS;
	}

	@Override
	public boolean hasPlainExit() {
		return false;
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "address", "secret-env", "match", "equals", "timeout");
		for (var required : List.of("secret-env", "match", "equals", "timeout")) {
			Settings.require(config, required);
		}
		if (!FIELD.matcher(Template.asText(config.get("match"))).matches()) {
			throw new IllegalArgumentException("'match' must name a field, such as order_id or data.order.id");
		}
		var timeout = Template.asText(config.get("timeout"));
		if (!timeout.contains("{{")) {
			duration(timeout);
		}
	}

	@Override
	public StepResult run(StepContext context) {
		var config = context.config();
		var value = Template.asText(Template.renderTree(config.get("equals"), context.data()));
		if (value.isBlank()) {
			// an empty value would be matched by any event with an empty field
			throw new IllegalArgumentException("'equals' gave no value to wait for");
		}
		var timeout = duration(Template.asText(Template.renderTree(config.get("timeout"), context.data())));
		var address = config.get("address") == null ? "" : Template.asText(config.get("address"));
		var await = new Await(address, Template.asText(config.get("secret-env")),
				Template.asText(config.get("match")), value, timeout);
		var output = new LinkedHashMap<String, Object>();
		output.put("address", "/hooks/" + address);
		output.put("match", await.field());
		output.put("equals", value);
		return new StepResult(output, false, null, null, await);
	}

	private static Duration duration(String text) {
		Duration time;
		try {
			time = DurationStyle.detectAndParse(text);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("'timeout' must be a time such as 30m, 2h or 3d");
		}
		if (!time.isPositive() || time.compareTo(LONGEST) > 0) {
			throw new IllegalArgumentException("'timeout' must be more than 0 and at most 30 days");
		}
		return time;
	}
}
