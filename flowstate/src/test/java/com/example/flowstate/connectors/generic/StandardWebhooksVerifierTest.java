package com.example.flowstate.connectors.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Uses the published example from the Standard Webhooks specification, not our own signing code. */
class StandardWebhooksVerifierTest {

	private static final String SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";
	private static final long SENT_AT = 1614265330;
	private static final byte[] BODY = "{\"test\": 2432232314}".getBytes(StandardCharsets.UTF_8);

	private final Map<String, String> headers = new HashMap<>(Map.of(
			"webhook-id", "msg_p5jXN8AQM9LWM0D4loKWxJek",
			"webhook-timestamp", Long.toString(SENT_AT),
			"webhook-signature", "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE="));

	@Test
	void acceptsThePublishedExample() {
		assertThat(at(SENT_AT).verify(headers::get, BODY, SECRET)).contains("msg_p5jXN8AQM9LWM0D4loKWxJek");
	}

	@ParameterizedTest
	@ValueSource(longs = { -300, 300 })
	void acceptsUpToFiveMinutesEitherWay(long offset) {
		assertThat(at(SENT_AT + offset).verify(headers::get, BODY, SECRET)).isPresent();
	}

	@ParameterizedTest
	@ValueSource(longs = { -301, 301 })
	void rejectsBeyondFiveMinutes(long offset) {
		assertThat(at(SENT_AT + offset).verify(headers::get, BODY, SECRET)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "soon", "-9223372036854775808", "99999999999999999999" })
	void rejectsUnusableTimestamps(String timestamp) {
		headers.put("webhook-timestamp", timestamp);

		assertThat(at(SENT_AT).verify(headers::get, BODY, SECRET)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "v1,", "v1,***", "g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=",
			"v2,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=" })
	void rejectsUnusableSignatures(String signature) {
		headers.put("webhook-signature", signature);

		assertThat(at(SENT_AT).verify(headers::get, BODY, SECRET)).isEmpty();
	}

	/** A dot in the ID would blur where the ID ends and the timestamp starts in the signed text. */
	@ParameterizedTest
	@ValueSource(strings = { "", "a.b" })
	void rejectsUnusableEventIds(String id) {
		headers.put("webhook-id", id);

		assertThat(at(SENT_AT).verify(headers::get, BODY, SECRET)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "whsec_", "whsec_c2hvcnQ=", "not base64 at all!" })
	void rejectsWeakOrMalformedSecretsWithoutEchoingThem(String secret) {
		assertThatThrownBy(() -> at(SENT_AT).requireValidSecret(secret))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessage("secret must be base64 of at least 24 bytes, optionally prefixed whsec_");
	}

	private static StandardWebhooksVerifier at(long epochSecond) {
		return new StandardWebhooksVerifier(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC));
	}
}
