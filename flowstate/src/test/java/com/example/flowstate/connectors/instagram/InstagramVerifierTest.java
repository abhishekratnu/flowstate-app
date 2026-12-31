package com.example.flowstate.connectors.instagram;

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

class InstagramVerifierTest {

	private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");

	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	private final InstagramVerifier verifier = new InstagramVerifier("agreed");

	@Test
	void acceptsItsOwnSignatureOnly() {
		var signature = "sha256=" + HexFormat.of().formatHex(Hmac.sha256(SECRET, bytes("{}")));

		assertThat(verifier.verify(Map.of("X-Hub-Signature-256", signature)::get, bytes("{}"), SECRET))
				.contains(signature);
		assertThat(verifier.verify(Map.of("X-Hub-Signature-256", signature)::get, bytes("[]"), SECRET)).isEmpty();
		assertThatThrownBy(() -> verifier.requireValidSecret("nope")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void answersTheAddressCheckOnlyWithTheAgreedToken() {
		var query = Map.of("hub.mode", "subscribe", "hub.verify_token", "agreed", "hub.challenge", "42");
		var wrong = Map.of("hub.mode", "subscribe", "hub.verify_token", "guess", "hub.challenge", "42");

		assertThat(verifier.challenge(query::get)).contains("42");
		assertThat(verifier.challenge(wrong::get)).isEmpty();
		assertThat(new InstagramVerifier("").challenge(query::get)).isEmpty();
	}


	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}
}
