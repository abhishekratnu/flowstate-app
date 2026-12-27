package com.example.flowstate.connector;

/** What the core knows about an app. Each implementation lives in its own package and is a bean. */
public interface Connector {

	/** The name a workflow file uses to pick this connector. */
	String id();

	WebhookVerifier webhookVerifier();
}
