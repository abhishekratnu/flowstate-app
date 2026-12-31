package com.example.flowstate.connectors.instagram;

import java.util.HexFormat;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com.example.flowstate.connector.Hmac;
import com.example.flowstate.connector.WebhookVerifier;

/**
 * HMAC-SHA256 over the body with the Meta app's secret, and a GET that proves the address, see
 * https://developers.facebook.com/docs/graph-api/webhooks/getting-started
 *
 * <p>No timestamp is signed, so an event is known by its signature: a captured request sent again is the
 * same event.
 */
class InstagramVerifier implements WebhookVerifier {

	private static final Pattern SECRET = Pattern.compile("[0-9a-f]{32}");

	private final String verifyToken;

	InstagramVerifier(String verifyToken) {
		this.verifyToken = verifyToken;
	}

	@Override
	public void requireValidSecret(String secret) {
		if (secret == null || !SECRET.matcher(secret).matches()) {
			throw new IllegalArgumentException("secret must be the app secret shown for the Meta app");
		}
	}

	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		var signature = header.apply("X-Hub-Signature-256");
		var expected = "sha256=" + HexFormat.of().formatHex(Hmac.sha256(secret, rawBody));
		return signature != null && Hmac.same(expected, signature) ? Optional.of(expected) : Optional.empty();
	}

	@Override
	public Optional<String> challenge(UnaryOperator<String> query) {
		var token = query.apply("hub.verify_token");
		return !verifyToken.isBlank() && "subscribe".equals(query.apply("hub.mode")) && token != null
				&& Hmac.same(verifyToken, token) ? Optional.ofNullable(query.apply("hub.challenge")) : Optional.empty();
	}
}
