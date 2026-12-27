package com.example.flowstate.connectors.generic;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.example.flowstate.connector.WebhookVerifier;

/** HMAC-SHA256 over {@code id.timestamp.body}, see https://www.standardwebhooks.com */
class StandardWebhooksVerifier implements WebhookVerifier {

	private static final long TOLERANCE_SECONDS = Duration.ofMinutes(5).toSeconds();
	private static final Pattern EVENT_ID = Pattern.compile("[^.]{1,256}");
	private static final Pattern TIMESTAMP = Pattern.compile("\\d{1,12}");
	private static final String BAD_SECRET = "secret must be base64 of at least 24 bytes, optionally prefixed whsec_";

	private final Clock clock;

	StandardWebhooksVerifier(Clock clock) {
		this.clock = clock;
	}

	@Override
	public void requireValidSecret(String secret) {
		key(secret);
	}

	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		var id = header.apply("webhook-id");
		var timestamp = header.apply("webhook-timestamp");
		var signatures = header.apply("webhook-signature");
		if (id == null || timestamp == null || signatures == null || !EVENT_ID.matcher(id).matches()
				|| !TIMESTAMP.matcher(timestamp).matches()) {
			return Optional.empty();
		}
		if (Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp)) > TOLERANCE_SECONDS) {
			return Optional.empty();
		}
		var expected = ("v1," + Base64.getEncoder().encodeToString(sign(key(secret), id + "." + timestamp + ".", rawBody)))
				.getBytes(StandardCharsets.UTF_8);
		// The header may list several signatures, for example while the sender rotates its secret.
		for (var candidate : signatures.split(" ")) {
			if (MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.UTF_8))) {
				return Optional.of(id);
			}
		}
		return Optional.empty();
	}

	private static byte[] key(String secret) {
		byte[] key;
		try {
			key = Base64.getDecoder().decode(secret.startsWith("whsec_") ? secret.substring(6) : secret);
		}
		catch (IllegalArgumentException e) {
			// not chained: the decoder's message quotes characters of the secret
			throw new IllegalArgumentException(BAD_SECRET);
		}
		if (key.length < 24) {
			throw new IllegalArgumentException(BAD_SECRET);
		}
		return key;
	}

	private static byte[] sign(byte[] key, String prefix, byte[] body) {
		try {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			mac.update(prefix.getBytes(StandardCharsets.UTF_8));
			return mac.doFinal(body);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 is unavailable", e);
		}
	}
}
