package com.example.flowstate.connectors.stripe;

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

class StripeVerifierTest {

	private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");

	private static final String SECRET = "whsec_abcdefghijklmnopqrstuvwx";
	private static final String BODY = "{\"id\":\"evt_1\"}";

	private final StripeVerifier verifier = new StripeVerifier(Clock.fixed(NOW, ZoneOffset.UTC));

	private String signature(Instant at) {
		return HexFormat.of().formatHex(Hmac.sha256(SECRET, bytes(at.getEpochSecond() + "." + BODY)));
	}

	@Test
	void knowsAnEventByItsIdAndAllowsSeveralSignatures() {
		var header = "t=" + NOW.getEpochSecond() + ",v1=" + "0".repeat(64) + ",v1=" + signature(NOW) + ",v0=x";

		assertThat(verifier.verify(Map.of("Stripe-Signature", header)::get, bytes(BODY), SECRET)).contains("evt_1");
	}

	@Test
	void refusesAnOldOrWrongSignature() {
		var old = NOW.minusSeconds(600);
		for (var header : new String[] { "t=" + old.getEpochSecond() + ",v1=" + signature(old),
				"t=" + NOW.getEpochSecond() + ",v1=" + "0".repeat(64), "t=" + NOW.getEpochSecond(), "junk" }) {
			assertThat(verifier.verify(Map.of("Stripe-Signature", header)::get, bytes(BODY), SECRET)).isEmpty();
		}
		assertThatThrownBy(() -> verifier.requireValidSecret("sk_live_x")).isInstanceOf(IllegalArgumentException.class);
	}


	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}
}
