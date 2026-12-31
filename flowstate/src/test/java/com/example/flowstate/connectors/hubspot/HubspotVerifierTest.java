package com.example.flowstate.connectors.hubspot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.example.flowstate.connector.Hmac;

class HubspotVerifierTest {

	private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");

	private static final String SECRET = "11111111-2222-3333-4444-555555555555";
	private static final String URL = "https://flow.example.com/hooks/abc";

	private final HubspotVerifier verifier = new HubspotVerifier(Clock.fixed(NOW, ZoneOffset.UTC));

	private java.util.Optional<String> send(String url, String body, Instant at) {
		var signature = Base64.getEncoder().encodeToString(
				Hmac.sha256(SECRET, bytes("POST" + URL + body + at.toEpochMilli())));
		return verifier.verify(url, Map.of("X-HubSpot-Request-Timestamp", Long.toString(at.toEpochMilli()),
				"X-HubSpot-Signature-v3", signature)::get, bytes(body), SECRET);
	}

	private static String event(int attempt) {
		return "[{\"eventId\":1,\"subscriptionId\":2,\"objectId\":3,\"occurredAt\":4,\"attemptNumber\":" + attempt + "}]";
	}

	@Test
	void aBatchSentAgainIsTheSameBatch() {
		var first = send(URL, event(0), NOW);

		assertThat(first).isPresent().isEqualTo(send(URL, event(1), NOW.plusSeconds(30)));
	}

	@Test
	void refusesAnotherAddressOrAnOldTimestamp() {
		assertThat(send(URL + "x", event(0), NOW)).isEmpty();
		assertThat(send(URL, event(0), NOW.minusSeconds(600))).isEmpty();
	}


	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}
}
