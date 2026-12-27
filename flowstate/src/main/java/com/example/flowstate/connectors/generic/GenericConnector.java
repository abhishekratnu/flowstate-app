package com.example.flowstate.connectors.generic;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Auth;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** For any sender that signs according to the Standard Webhooks specification, and any API that takes a key. */
@Component
public class GenericConnector implements Connector {

	private final WebhookVerifier verifier;

	public GenericConnector(Clock clock) {
		this.verifier = new StandardWebhooksVerifier(clock);
	}

	@Override
	public String id() {
		return "generic";
	}

	@Override
	public String label() {
		return "Any API with a key";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}

	@Override
	public Optional<Auth> auth() {
		return Optional.of(new Auth.ApiKey(List.of(), "Authorization", "Bearer "));
	}
}
