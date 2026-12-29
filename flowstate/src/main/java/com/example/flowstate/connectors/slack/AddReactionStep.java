package com.example.flowstate.connectors.slack;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.Accounts;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.steps.HttpStep;

@Component
class AddReactionStep extends SlackStep {

	AddReactionStep(HttpStep http, Accounts accounts, @Value("${flowstate.slack.base-url}") String base) {
		super(http, accounts, base, "reactions.add");
	}

	@Override
	public String type() {
		return "slack-add-reaction";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Add a Slack reaction", "React to a message with an emoji", List.of(
				Field.of("connection", "Connection", Kind.CONNECTION, true, "Your Slack connection.", ""),
				Field.of("channel", "Channel", Kind.TEXT, true, "The message's channel ID.",
						"{{trigger.body.event.channel}}"),
				Field.of("timestamp", "Message time", Kind.TEXT, true, "The message's ts.",
						"{{trigger.body.event.ts}}"),
				Field.of("name", "Emoji", Kind.TEXT, true, "Its name, without colons.", "eyes")),
				false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		require(config, "connection", "channel", "timestamp", "name");
		only(config, "connection", "channel", "timestamp", "name");
		super.validate(config);
	}

	@Override
	Map<String, Object> arguments(Map<String, Object> config) {
		var emoji = config.get("name") instanceof String name ? name.replace(":", "") : config.get("name");
		return Map.of("channel", config.get("channel"), "timestamp", config.get("timestamp"), "name", emoji);
	}

	@Override
	Object output(Map<?, ?> answer) {
		return Map.of("added", true);
	}

	@Override
	boolean isDone(String error) {
		return error.equals("already_reacted");
	}
}
