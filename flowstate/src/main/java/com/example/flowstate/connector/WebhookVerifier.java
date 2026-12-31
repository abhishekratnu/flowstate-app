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
	 * For an app that signs the address it sends to as well.
	 *
	 * @param url the public address the request was sent to
	 */
	default Optional<String> verify(String url, UnaryOperator<String> header, byte[] rawBody, String secret) {
		return verify(header, rawBody, secret);
	}

	/**
	 * Some apps check an address with a GET before using it. Nothing is signed, so the app has to show
	 * that it knows something agreed beforehand.
	 *
	 * @param query looks up a query parameter by name, or returns null
	 * @return the text to answer with, or empty to say there is nothing here
	 */
	default Optional<String> challenge(UnaryOperator<String> query) {
		return Optional.empty();
	}

	/**
	 * Some apps check an address before using it. Asked only about a body that passed {@link #verify}.
	 *
	 * @return the text to answer with, in which case nothing is stored, or empty for an ordinary event
	 */
	default Optional<String> handshake(byte[] rawBody) {
		return Optional.empty();
	}
}
