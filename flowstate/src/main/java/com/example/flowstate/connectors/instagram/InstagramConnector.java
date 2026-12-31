package com.example.flowstate.connectors.instagram;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.connector.WebhookVerifier;

/** Events from Instagram. To call Instagram, use an API key connection in an http step. */
@Component
public class InstagramConnector implements Connector {

	private final WebhookVerifier verifier;

	public InstagramConnector(@Value("${FLOWSTATE_INSTAGRAM_VERIFY_TOKEN:}") String verifyToken) {
		this.verifier = new InstagramVerifier(verifyToken);
	}

	@Override
	public String id() {
		return "instagram";
	}

	@Override
	public String label() {
		return "Instagram";
	}

	@Override
	public WebhookVerifier webhookVerifier() {
		return verifier;
	}
}
