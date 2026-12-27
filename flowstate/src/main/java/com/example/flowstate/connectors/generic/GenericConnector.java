package com.example.flowstate.connectors.generic;

import java.time.Clock;

import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** For any sender that signs according to the Standard Webhooks specification. */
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
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}
}
