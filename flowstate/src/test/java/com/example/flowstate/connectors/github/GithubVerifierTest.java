package com.example.flowstate.connectors.github;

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

class GithubVerifierTest {

	private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");

	private final GithubVerifier verifier = new GithubVerifier();

	/** The example in GitHub's documentation. */
	@Test
	void acceptsThePublishedExampleAndKnowsItBySignature() {
		var signature = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";

		assertThat(verifier.verify(Map.of("X-Hub-Signature-256", signature)::get, bytes("Hello, World!"),
				"It's a Secret to Everybody")).contains(signature);
		assertThat(verifier.verify(Map.of("X-Hub-Signature-256", signature)::get, bytes("Hello, World?"),
				"It's a Secret to Everybody")).isEmpty();
		assertThat(verifier.verify(name -> null, bytes("Hello, World!"), "It's a Secret to Everybody")).isEmpty();
	}

	@Test
	void answersThePingWithoutTakingIt() {
		assertThat(verifier.handshake(bytes("{\"zen\":\"x\",\"hook_id\":1}"))).contains("pong");
		assertThat(verifier.handshake(bytes("{\"action\":\"opened\"}"))).isEmpty();
		assertThatThrownBy(() -> verifier.requireValidSecret("short")).isInstanceOf(IllegalArgumentException.class);
	}


	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}
}
