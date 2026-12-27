package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

import com.example.flowstate.IntegrationTest;

/** Over real HTTP, as it arrives from a proxy on this machine that names the caller. */
@IntegrationTest
@TestPropertySource(properties = "flowstate.login.max-attempts=3")
class LoginThrottleWebTest {

	@LocalServerPort
	int port;

	@Test
	void guessingIsStoppedForThatCallerOnly() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertThat(signIn("203.0.113.7", "wrong").statusCode()).isEqualTo(302);
		}

		var refused = signIn("203.0.113.7", IntegrationTest.PASSWORD);
		assertThat(refused.statusCode()).isEqualTo(429);
		assertThat(refused.headers().firstValue("Retry-After")).contains("900");

		assertThat(signIn("203.0.113.8", IntegrationTest.PASSWORD).headers().firstValue("Location").orElse(""))
				.doesNotContain("error");
	}

	@Test
	void signingInStartsTheCountAgain() throws Exception {
		for (int round = 0; round < 3; round++) {
			signIn("203.0.113.9", "wrong");
			signIn("203.0.113.9", "wrong");
			assertThat(signIn("203.0.113.9", IntegrationTest.PASSWORD).statusCode()).isEqualTo(302);
		}
	}

	private HttpResponse<String> signIn(String from, String password) throws IOException, InterruptedException {
		try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build()) {
			var login = URI.create("http://127.0.0.1:" + port + "/login");
			var page = client.send(HttpRequest.newBuilder(login).build(), HttpResponse.BodyHandlers.ofString());
			var token = Pattern.compile("name=\"_csrf\" type=\"hidden\" value=\"([^\"]+)\"").matcher(page.body());
			assertThat(token.find()).isTrue();
			var form = "username=" + IntegrationTest.USERNAME + "&password="
					+ URLEncoder.encode(password, StandardCharsets.UTF_8) + "&_csrf=" + token.group(1);
			return client.send(HttpRequest.newBuilder(login)
					.header("Content-Type", "application/x-www-form-urlencoded")
					.header("X-Forwarded-For", from)
					.POST(HttpRequest.BodyPublishers.ofString(form))
					.build(), HttpResponse.BodyHandlers.ofString());
		}
	}
}
