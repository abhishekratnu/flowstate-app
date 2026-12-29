package com.example.flowstate.connectors.slack;

import java.util.LinkedHashMap;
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
class SendMessageStep extends SlackStep {

	SendMessageStep(HttpStep http, Accounts accounts, @Value("${flowstate.slack.base-url}") String base) {
		super(http, accounts, base, "chat.postMessage");
	}

	@Override
	public String type() {
		return "slack-send-message";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Send a Slack message", "Post to a channel", List.of(
				Field.of("connection", "Connection", Kind.CONNECTION, true, "Your Slack connection.", ""),
				Field.of("channel", "Channel", Kind.TEXT, true, "A channel ID or #name. Invite the bot to it first.",
						"{{trigger.body.event.channel}}"),
				Field.of("text", "Message", Kind.LONG_TEXT, true, "", "Hello from Flowstate"),
				Field.of("thread", "Reply in thread", Kind.TEXT, false, "The time (ts) of the message to reply to.",
						"{{trigger.body.event.ts}}")),
				false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		require(config, "connection", "channel", "text");
		only(config, "connection", "channel", "text", "thread");
		super.validate(config);
	}

	@Override
	Map<String, Object> arguments(Map<String, Object> config) {
		var arguments = new LinkedHashMap<String, Object>();
		arguments.put("channel", config.get("channel"));
		arguments.put("text", config.get("text"));
		if (config.get("thread") != null) {
			arguments.put("thread_ts", config.get("thread"));
		}
		return arguments;
	}

	@Override
	Object output(Map<?, ?> answer) {
		return Map.of("channel", String.valueOf(answer.get("channel")), "ts", String.valueOf(answer.get("ts")));
	}
}
