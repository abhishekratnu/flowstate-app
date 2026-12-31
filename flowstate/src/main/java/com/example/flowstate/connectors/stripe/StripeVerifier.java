package com.example.flowstate.connectors.stripe;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com.example.flowstate.connector.Hmac;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** HMAC-SHA256 over {@code timestamp.body}, see https://docs.stripe.com/webhooks */
class StripeVerifier implements WebhookVerifier {

	private static final long TOLERANCE_SECONDS = Duration.ofMinutes(5).toSeconds();
	private static final Pattern TIMESTAMP = Pattern.compile("\\d{1,12}");
	private static final Pattern SECRET = Pattern.compile("whsec_[A-Za-z0-9+/=]{16,200}");
	private static final Pattern EVENT_ID = Pattern.compile("[^.]{1,256}");
	private static final JsonMapper JSON = JsonMapper.shared();

	private final Clock clock;

	StripeVerifier(Clock clock) {
		this.clock = clock;
	}

	@Override
	public void requireValidSecret(String secret) {
		if (secret == null || !SECRET.matcher(secret).matches()) {
			throw new IllegalArgumentException("secret must be the endpoint's signing secret, starting whsec_");
		}
	}

	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		var signature = header.apply("Stripe-Signature");
		if (signature == null) {
			return Optional.empty();
		}
		String timestamp = null;
		var given = new ArrayList<String>();
		for (var item : signature.split(",")) {
			var pair = item.split("=", 2);
			if (pair.length == 2 && pair[0].equals("t")) {
				timestamp = pair[1];
			}
			else if (pair.length == 2 && pair[0].equals("v1")) {
				given.add(pair[1]);
			}
		}
		if (timestamp == null || !TIMESTAMP.matcher(timestamp).matches()
				|| Math.abs(clock.instant().getEpochSecond() - Long.parseLong(timestamp)) > TOLERANCE_SECONDS) {
			return Optional.empty();
		}
		// the key is the whole secret as shown, prefix included
		var expected = HexFormat.of().formatHex(
				Hmac.sha256(secret, (timestamp + ".").getBytes(StandardCharsets.UTF_8), rawBody));
		if (given.stream().noneMatch(candidate -> Hmac.same(expected, candidate))) {
			return Optional.empty();
		}
		// Stripe keeps the event's ID when it sends it again, under a new signature
		return Optional.of(eventId(rawBody).orElse(expected));
	}

	private static Optional<String> eventId(byte[] body) {
		try {
			return JSON.readValue(new String(body, StandardCharsets.UTF_8), Object.class) instanceof Map<?, ?> event
					&& event.get("id") instanceof String id && EVENT_ID.matcher(id).matches()
							? Optional.of(id) : Optional.empty();
		}
		catch (JacksonException e) {
			return Optional.empty();
		}
	}
}
