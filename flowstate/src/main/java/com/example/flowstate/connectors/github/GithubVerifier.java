package com.example.flowstate.connectors.github;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com.example.flowstate.connector.Hmac;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * HMAC-SHA256 over the body, see
 * https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries
 *
 * <p>GitHub signs no timestamp, so old requests cannot be told by their age. The delivery ID is not signed
 * either, so the event is known by its signature: a captured request sent again is the same event.
 */
class GithubVerifier implements WebhookVerifier {

	private static final Pattern SECRET = Pattern.compile("\\S{16,200}");
	private static final JsonMapper JSON = JsonMapper.shared();

	@Override
	public void requireValidSecret(String secret) {
		if (secret == null || !SECRET.matcher(secret).matches()) {
			throw new IllegalArgumentException("secret must be at least 16 characters without spaces");
		}
	}

	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		var signature = header.apply("X-Hub-Signature-256");
		var expected = "sha256=" + HexFormat.of().formatHex(Hmac.sha256(secret, rawBody));
		return signature != null && Hmac.same(expected, signature) ? Optional.of(expected) : Optional.empty();
	}

	/** The ping sent when a webhook is added is not an event to act on. */
	@Override
	public Optional<String> handshake(byte[] rawBody) {
		try {
			return JSON.readValue(new String(rawBody, StandardCharsets.UTF_8), Object.class) instanceof Map<?, ?> body
					&& body.containsKey("zen") && body.containsKey("hook_id") ? Optional.of("pong") : Optional.empty();
		}
		catch (JacksonException e) {
			return Optional.empty();
		}
	}
}
