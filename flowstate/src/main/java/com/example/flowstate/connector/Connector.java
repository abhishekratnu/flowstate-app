package com.example.flowstate.connector;

import java.util.Optional;

/** What the core knows about an app. Each implementation lives in its own package and is a bean. */
public interface Connector {

	/** The name a workflow file uses to pick this connector. */
	String id();

	/** What people call the app. */
	default String label() {
		return id();
	}

	WebhookVerifier webhookVerifier();

	/** How to connect an account at the app, if its steps need one. */
	default Optional<Auth> auth() {
		return Optional.empty();
	}

	/** For an app whose users install it once and then get all its events. */
	default Optional<AppEvents> appEvents() {
		return Optional.empty();
	}
}
