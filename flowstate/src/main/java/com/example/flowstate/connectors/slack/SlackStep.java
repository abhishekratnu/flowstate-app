package com.example.flowstate.connectors.slack;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.example.flowstate.connection.Accounts;
import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.engine.steps.HttpStep;

/**
 * A call to Slack's Web API. The sending is the http step's, so its rules on hosts, redirects, time, size
 * and keeping the token out of history hold here too. Slack reports a failure inside a successful answer,
 * which is what this adds.
 */
abstract class SlackStep implements Step {

	/** What Slack says when the access itself is over. */
	private static final Set<String> ACCESS_OVER = Set.of("invalid_auth", "token_revoked", "token_expired",
			"account_inactive", "not_authed");

	private final HttpStep http;
	private final Accounts accounts;
	private final String url;

	SlackStep(HttpStep http, Accounts accounts, String base, String method) {
		this.http = http;
		this.accounts = accounts;
		this.url = base + "/api/" + method;
	}

	@Override
	public boolean actsOutside() {
		return true;
	}

	/** @return what Slack's method is sent; expressions in it are rendered on the way, and only once */
	abstract Map<String, Object> arguments(Map<String, Object> config);

	/** @return what to keep of a successful answer */
	abstract Object output(Map<?, ?> answer);

	/** An error code that means the thing is already as wanted. */
	boolean isDone(String error) {
		return false;
	}

	static void require(Map<String, Object> config, String... needed) {
		for (var name : needed) {
			if (config.get(name) == null || String.valueOf(config.get(name)).isBlank()) {
				throw new IllegalArgumentException("needs the setting '" + name + "'");
			}
		}
	}

	static void only(Map<String, Object> config, String... allowed) {
		var names = Set.of(allowed);
		config.keySet().stream().filter(key -> !names.contains(key)).findFirst().ifPresent(key -> {
			throw new IllegalArgumentException("unknown setting " + key);
		});
	}

	@Override
	public void validate(Map<String, Object> config) {
		http.validate(request(config));
	}

	private Map<String, Object> request(Map<String, Object> config) {
		var request = new LinkedHashMap<String, Object>();
		request.put("method", "POST");
		request.put("url", url);
		request.put("connection", config.get("connection"));
		request.put("headers", Map.of("Content-Type", "application/json; charset=utf-8"));
		request.put("body", arguments(config));
		return request;
	}

	@Override
	public StepResult run(StepContext context) throws Exception {
		var name = String.valueOf(context.config().get("connection"));
		var request = request(context.config());
		var access = accounts.access(name);
		var result = http.run(new StepContext(context.workflow(), context.runId(), context.nodeId(),
				context.triggerBody(), request, context.data(), context.inputs()));
		if (!(result.output() instanceof Map<?, ?> response && response.get("body") instanceof Map<?, ?> answer)) {
			throw new IOException("Slack's answer could not be read");
		}
		if (!Boolean.TRUE.equals(answer.get("ok"))) {
			var error = String.valueOf(answer.get("error"));
			var code = error.matches("[a-z0-9_]{1,64}") ? error : "unknown error";
			if (ACCESS_OVER.contains(code)) {
				accounts.lost(name, access);
			}
			if (!isDone(code)) {
				throw new IOException("Slack refused: " + code);
			}
		}
		return StepResult.of(output(answer));
	}
}
