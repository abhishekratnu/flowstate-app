package com.example.flowstate.connectors.github;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.databind.json.JsonMapper;

/** Events from GitHub, from a repository webhook or from the GitHub App. To call GitHub, use an API key connection in an http step. */
@Component
public class GithubConnector implements Connector {

	private final WebhookVerifier verifier;

	private final AppEvents app;

	public GithubConnector(Environment environment, JsonMapper json,
			@Value("${flowstate.github.web-url}") String web, @Value("${flowstate.github.api-url}") String api) {
		this.verifier = new GithubVerifier();
		this.app = new GithubApp(environment, json, web, api);
	}

	@Override
	public String id() {
		return "github";
	}

	@Override
	public String label() {
		return "GitHub";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}

	@Override
	public Optional<AppEvents> appEvents() {
		return Optional.of(app);
	}
}
