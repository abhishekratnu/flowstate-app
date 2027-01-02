package com.example.flowstate.connectors.slack;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.stereotype.Component;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Auth;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.databind.json.JsonMapper;

/**
 * Slack, signed in to as a bot. The Slack app must have PKCE switched on, which makes it a public client:
 * its client secret is never used.
 */
@Component
public class SlackConnector implements Connector {

	/** One entry, because Slack separates them with commas rather than spaces. */
	private static final List<String> SCOPES = List
			.of("chat:write,reactions:write,reactions:read,app_mentions:read,channels:history,users:read");

	private final WebhookVerifier verifier;
	private final Auth auth;
	private final AppEvents events;

	public SlackConnector(Clock clock, JsonMapper json, Environment environment,
			@Value("${flowstate.slack.base-url}") String base) {
		this.verifier = new SlackVerifier(clock, json);
		this.auth = new Auth.OAuth2(base + "/oauth/v2/authorize", base + "/api/oauth.v2.access", SCOPES,
				List.of(base), Map.of(), ClientAuthenticationMethod.NONE, "bot");
		this.events = new SlackEvents(verifier, json, environment, base);
	}

	@Override
	public String id() {
		return "slack";
	}

	@Override
	public String label() {
		return "Slack";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}

	@Override
	public Optional<Auth> auth() {
		return Optional.of(auth);
	}

	@Override
	public Optional<AppEvents> appEvents() {
		return Optional.of(events);
	}
}
