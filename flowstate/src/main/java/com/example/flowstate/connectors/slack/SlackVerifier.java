package com.example.flowstate.connectors.slack;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** HMAC-SHA256 over {@code v0:timestamp:body}, see https://docs.slack.dev/authentication/verifying-requests-from-slack/ */
class SlackVerifier implements WebhookVerifier {

	private static final long TOLERANCE_SECONDS = Duration.ofMinutes(5).toSeconds();
	private static final Pattern TIMESTAMP = Pattern.compile("\\d{1,12}");
	private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9]{16,128}");

	private final Clock clock;
	private final JsonMapper json;

	SlackVerifier(Clock clock, JsonMapper json) {
		this.clock = clock;
		this.json = json;
	}

	@Override
	public void requireValidSecret(String secret) {
		if (!SECRET.matcher(secret).matches()) {
			throw new IllegalArgumentException("secret must be the signing secret shown for the Slack app");
		}
	}

	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		var timestamp = header.apply("X-Slack-Request-Timestamp");
		var signature = header.apply("X-Slack-Signature");
		if (timestamp == null || signature == null || !TIMESTAMP.matcher(timestamp).matches()
				|| Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp)) > TOLERANCE_SECONDS) {
			return Optional.empty();
		}
		var expected = "v0=" + HexFormat.of().formatHex(sign(secret, "v0:" + timestamp + ":", rawBody));
		if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
				signature.getBytes(StandardCharsets.UTF_8))) {
			return Optional.empty();
		}
		// Slack repeats event_id when it sends an event again; what has none is told apart by its signature
		return Optional.of(read(rawBody).get("event_id") instanceof String id && !id.isBlank() && id.length() <= 256
				? id : expected);
	}

	@Override
	public Optional<String> handshake(byte[] rawBody) {
		var body = read(rawBody);
		return "url_verification".equals(body.get("type")) && body.get("challenge") instanceof String challenge
				? Optional.of(challenge) : Optional.empty();
	}

	private Map<?, ?> read(byte[] body) {
		try {
			return json.readValue(body, Object.class) instanceof Map<?, ?> map ? map : Map.of();
		}
		catch (JacksonException e) {
			return Map.of();
		}
	}

	private static byte[] sign(String secret, String prefix, byte[] body) {
		try {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update(prefix.getBytes(StandardCharsets.UTF_8));
			return mac.doFinal(body);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 is unavailable", e);
		}
	}
}
