package com.example.flowstate.engine.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** The way other users' requests are sent, allowed here to reach a local server. */
class GuardedClientTest {

	private final GuardedClient client = new GuardedClient(Duration.ofSeconds(1), 1000, address -> true);
	private HttpServer server;
	private String base;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(Executors.newCachedThreadPool());
		server.createContext("/", exchange -> {
			var sent = exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("X-Token") + " "
					+ new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			var path = exchange.getRequestURI().getPath();
			if (path.equals("/slow")) {
				sleep();
			}
			if (path.equals("/redirect")) {
				exchange.getResponseHeaders().add("Location", "/elsewhere");
			}
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			var body = (path.equals("/big") ? "x".repeat(2000) : sent).getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(path.equals("/redirect") ? 302 : 200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		base = "http://localhost:" + server.getAddress().getPort();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@Test
	void sendsWhatWasWrittenAndReadsTheAnswer() throws Exception {
		var body = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
		var request = HttpRequest.newBuilder(URI.create(base + "/")).header("X-Token", "t")
				.method("PATCH", HttpRequest.BodyPublishers.ofByteArray(body)).build();

		var answer = client.send(request, body);

		assertThat(answer.status()).isEqualTo(200);
		assertThat(answer.contentType()).isEqualTo("application/json");
		assertThat(new String(answer.body(), StandardCharsets.UTF_8)).isEqualTo("PATCH t {\"a\":1}");
	}

	@Test
	void doesNotFollowRedirects() throws Exception {
		assertThat(client.send(get("/redirect"), null).status()).isEqualTo(302);
	}

	@Test
	void givesUpOnAnAnswerThatIsTooLargeOrTooSlow() {
		assertThatThrownBy(() -> client.send(get("/big"), null)).hasMessageContaining("larger than");
		assertThatThrownBy(() -> client.send(get("/slow"), null)).isInstanceOf(IOException.class);
	}

	private HttpRequest get(String path) {
		return HttpRequest.newBuilder(URI.create(base + path)).build();
	}

	private static void sleep() {
		try {
			Thread.sleep(3000);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
