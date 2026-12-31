package com.example.flowstate.connectors.hubspot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.example.flowstate.connector.Hmac;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * HubSpot's version 3 signature: HMAC-SHA256 over method, address, body and timestamp, see
 * https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/request-validation
 */
class HubspotVerifier implements WebhookVerifier {

	private static final long TOLERANCE_MILLIS = Duration.ofMinutes(5).toMillis();
	private static final Pattern TIMESTAMP = Pattern.compile("\\d{1,15}");
	private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9-]{20,200}");
	private static final JsonMapper JSON = JsonMapper.shared();

	private final Clock clock;

	HubspotVerifier(Clock clock) {
		this.clock = clock;
	}

	@Override
	public void requireValidSecret(String secret) {
		if (secret == null || !SECRET.matcher(secret).matches()) {
			throw new IllegalArgumentException("secret must be the client secret shown for the HubSpot app");
		}
	}

	/** Nothing is authentic without the address, which is part of what is signed. */
	@Override
	public Optional<String> verify(UnaryOperator<String> header, byte[] rawBody, String secret) {
		return Optional.empty();
	}

	@Override
	public Optional<String> verify(String url, UnaryOperator<String> header, byte[] rawBody, String secret) {
		var timestamp = header.apply("X-HubSpot-Request-Timestamp");
		var signature = header.apply("X-HubSpot-Signature-v3");
		if (timestamp == null || signature == null || !TIMESTAMP.matcher(timestamp).matches()
				|| Math.abs(clock.millis() - Long.parseLong(timestamp)) > TOLERANCE_MILLIS) {
			return Optional.empty();
		}
		var expected = Base64.getEncoder().encodeToString(Hmac.sha256(secret,
				("POST" + url).getBytes(StandardCharsets.UTF_8), rawBody,
				timestamp.getBytes(StandardCharsets.UTF_8)));
		return Hmac.same(expected, signature) ? Optional.of(batchId(rawBody)) : Optional.empty();
	}

	/**
	 * A request holds a list of events, and is sent again with a higher attempt number and a new signature.
	 * It is known by the events in it. HubSpot does not promise that an event ID alone is unique.
	 */
	private static String batchId(byte[] body) {
		var text = new String(body, StandardCharsets.UTF_8);
		try {
			if (JSON.readValue(text, Object.class) instanceof List<?> events && !events.isEmpty()
					&& events.stream().allMatch(event -> event instanceof Map<?, ?> map && map.get("eventId") != null)) {
				text = events.stream().map(event -> (Map<?, ?>) event)
						.map(event -> event.get("subscriptionId") + ":" + event.get("eventId") + ":"
								+ event.get("objectId") + ":" + event.get("occurredAt"))
						.sorted().collect(Collectors.joining(","));
			}
		}
		catch (JacksonException e) {
			// not JSON: known by the body itself
		}
		try {
			return HexFormat.of()
					.formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is unavailable", e);
		}
	}
}
