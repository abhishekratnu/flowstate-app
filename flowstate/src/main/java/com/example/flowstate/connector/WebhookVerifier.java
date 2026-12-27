package com.example.flowstate.connector;

import java.util.Optional;
import java.util.function.UnaryOperator;

public interface WebhookVerifier {

	/** Fails with {@link IllegalArgumentException}, without echoing the secret, if it cannot be used. */
	void requireValidSecret(String secret);

	/**
	 * Checks signature (in constant time) and age on the raw body.
	 *
	 * @param header looks up a request header by name, or returns null
	 * @return the event ID if the request is authentic and fresh, otherwise empty
	 */
	Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret);
}
