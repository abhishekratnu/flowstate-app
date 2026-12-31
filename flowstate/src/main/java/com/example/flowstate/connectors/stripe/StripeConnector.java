package com.example.flowstate.connectors.stripe;

import java.time.Clock;

import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** Events from Stripe. To call Stripe, use an API key connection in an http step. */
@Component
public class StripeConnector implements Connector {

	private final WebhookVerifier verifier;

	public StripeConnector(Clock clock) {
		this.verifier = new StripeVerifier(clock);
	}

	@Override
	public String id() {
		return "stripe";
	}

	@Override
	public String label() {
		return "Stripe";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}
}
