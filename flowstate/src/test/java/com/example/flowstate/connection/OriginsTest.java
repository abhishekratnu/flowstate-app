package com.example.flowstate.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class OriginsTest {

	@ParameterizedTest
	@CsvSource({ "api.example.com,https://api.example.com", "https://API.example.com/,https://api.example.com",
			"https://api.example.com:443,https://api.example.com", "api.example.com:8443,https://api.example.com:8443",
			"http://127.0.0.1:9000,http://127.0.0.1:9000", "http://localhost:80,http://localhost" })
	void aHostIsWrittenOneWay(String typed, String expected) {
		assertThat(Origins.parse(typed)).isEqualTo(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://api.example.com", "https://api.example.com/v1", "https://me@api.example.com", "*.example.com",
			"", "ftp://example.com", "https://a.com?x", "a b" })
	void anythingElseIsRefused(String typed) {
		assertThatThrownBy(() -> Origins.parse(typed)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theWholeAddressCounts() {
		assertThat(Origins.of(URI.create("https://API.example.com:443/v1?q=1"))).isEqualTo("https://api.example.com");
		assertThat(Origins.of(URI.create("http://api.example.com/"))).isNotEqualTo("https://api.example.com");
		assertThat(Origins.of(URI.create("https://api.example.com.evil.com/"))).isNotEqualTo("https://api.example.com");
	}
}
