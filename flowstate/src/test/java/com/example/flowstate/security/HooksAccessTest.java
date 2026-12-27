package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.example.flowstate.IntegrationTest;

/** Over real HTTP, because MockMvc does not perform the servlet error dispatch. */
@IntegrationTest
class HooksAccessTest {

	@LocalServerPort
	int port;

	@Test
	void hookPostNeedsNeitherLoginNorCsrfToken() throws Exception {
		// No receiver yet, so "not found" is the proof that security let it through.
		assertThat(post("/hooks/abc123").statusCode()).isEqualTo(404);
	}

	@Test
	void otherPostsAreStillRefused() throws Exception {
		assertThat(post("/settings").statusCode()).isIn(302, 401, 403);
	}

	private HttpResponse<String> post(String path) throws IOException, InterruptedException {
		try (var client = HttpClient.newHttpClient()) {
			var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString("{}"))
					.build();
			return client.send(request, HttpResponse.BodyHandlers.ofString());
		}
	}
}
