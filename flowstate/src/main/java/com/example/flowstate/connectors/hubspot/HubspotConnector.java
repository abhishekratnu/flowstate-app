package com.example.flowstate.connectors.hubspot;

import java.time.Clock;

import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** Events from HubSpot. To call HubSpot, use an API key connection in an http step. */
@Component
public class HubspotConnector implements Connector {

	private final WebhookVerifier verifier;

	public HubspotConnector(Clock clock) {
		this.verifier = new HubspotVerifier(clock);
	}

	@Override
	public String id() {
		return "hubspot";
	}

	@Override
	public String label() {
		return "HubSpot";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}
}
