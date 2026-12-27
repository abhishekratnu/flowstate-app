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

/**
 * Gives the list to repeat over. The engine does the repeating: the steps on the "each" exit run once per
 * item, and then those on the ordinary exit.
 */
@Component
public class LoopStep implements Step {

	private static final int DEFAULT_LIMIT = 100;
	private static final int MAX_LIMIT = 1000;

	@Override
	public String type() {
		return "loop";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Loop", "Repeat steps for each item in a list", List.of(
				Field.of("over", "List", Kind.TEXT, true, "Steps on \"each\" read {{loop.item}} and {{loop.index}}.",
						"{{trigger.body.items}}"),
				Field.of("limit", "Most items", Kind.TEXT, false,
						"A longer list fails the step. 100 if empty, at most 1000.", "100")),
				false, List.of("each"), null, true);
	}

	@Override
	public List<String> ports(Map<String, Object> config) {
		return List.of("each");
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "over", "limit");
		Settings.require(config, "over");
		limit(config);
	}

	@Override
	public StepResult run(StepContext context) {
		if (!(Template.renderTree(context.config().get("over"), context.data()) instanceof List<?> items)) {
			throw new IllegalArgumentException("'over' must give a list");
		}
		var limit = limit(context.config());
		if (items.size() > limit) {
			throw new IllegalArgumentException("the list has %d items, and the limit is %d".formatted(items.size(), limit));
		}
		return StepResult.of(Map.of("items", items, "count", items.size()));
	}

	private static int limit(Map<String, Object> config) {
		var written = config.get("limit");
		if (written == null) {
			return DEFAULT_LIMIT;
		}
		try {
			var limit = Integer.parseInt(Template.asText(written).trim());
			if (limit >= 1 && limit <= MAX_LIMIT) {
				return limit;
			}
		}
		catch (NumberFormatException e) {
			// said below
		}
		throw new IllegalArgumentException("'limit' must be a number from 1 to " + MAX_LIMIT);
	}
}
