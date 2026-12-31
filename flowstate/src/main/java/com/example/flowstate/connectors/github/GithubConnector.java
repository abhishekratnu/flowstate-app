package com.example.flowstate.connectors.github;

import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** Events from GitHub. To call GitHub, use an API key connection in an http step. */
@Component
public class GithubConnector implements Connector {

	private final WebhookVerifier verifier;

	public GithubConnector() {
		this.verifier = new GithubVerifier();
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
}
