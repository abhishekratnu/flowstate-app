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

	/**
	 * Some apps check an address before using it. Asked only about a body that passed {@link #verify}.
	 *
	 * @return the text to answer with, in which case nothing is stored, or empty for an ordinary event
	 */
	default Optional<String> handshake(byte[] rawBody) {
		return Optional.empty();
	}
}
