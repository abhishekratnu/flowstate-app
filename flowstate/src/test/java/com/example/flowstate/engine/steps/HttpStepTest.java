package com.example.flowstate.engine.steps;

import static com.example.flowstate.engine.steps.Contexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.example.flowstate.connection.Accounts;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

class HttpStepTest {

	record Received(String method, String uri, String auth, String contentType, String body) {
	}

	private final List<Received> received = new CopyOnWriteArrayList<>();
	private final HttpStep step = new HttpStep(JsonMapper.builder().build(), Duration.ofSeconds(1), 1000, Accounts.NONE);
	private HttpServer server;
	private String base;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(Executors.newCachedThreadPool());
		server.createContext("/", exchange -> {
			var request = exchange.getRequestHeaders();
			received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
					request.getFirst("Authorization"), request.getFirst("Content-Type"),
					new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
			var path = exchange.getRequestURI().getPath();
			var status = 200;
			var body = "{\"ok\":true}";
			if (path.equals("/redirect")) {
				status = 302;
				exchange.getResponseHeaders().add("Location", "/elsewhere");
			}
			if (path.equals("/broken")) {
				status = 500;
				body = "bad token s3cret-value";
			}
			if (path.equals("/echo")) {
				body = "{\"you sent\":\"Bearer s3cret-value\"}";
			}
			if (path.equals("/big")) {
				body = "x".repeat(1001);
			}
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, 0);
			if (path.equals("/slow")) {
				try {
					exchange.getResponseBody().flush();
					Thread.sleep(3000);
				}
				catch (InterruptedException e) {
					return;
				}
			}
			exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
			exchange.close();
		});
		server.start();
		base = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@Test
	void sendsAJsonBodyAndReadsAJsonAnswer() throws Exception {
		var config = Map.<String, Object>of("url", base + "/a", "body", Map.of("email", "{{trigger.body.email}}"));

		var result = step.run(context(config, Map.of("email", "a@b.com")));

		assertThat(result.output()).isEqualTo(Map.of("status", 200, "body", Map.of("ok", true)));
		assertThat(received).containsExactly(
				new Received("POST", "/a", null, "application/json", "{\"email\":\"a@b.com\"}"));
	}

	@Test
	void dataInTheUrlIsEncodedSoItStaysData() throws Exception {
		var config = Map.<String, Object>of("url", base + "/u/{{trigger.body.id}}?q={{trigger.body.id}}");

		step.run(context(config, Map.of("id", "a/b?c=1&d #")));

		assertThat(received).singleElement().extracting(Received::uri)
				.isEqualTo("/u/a%2Fb%3Fc%3D1%26d%20%23?q=a%2Fb%3Fc%3D1%26d%20%23");
	}

	@Test
	void dataCannotClimbOutOfThePath() {
		var config = Map.<String, Object>of("url", base + "/u/{{trigger.body.id}}/x");

		assertThatThrownBy(() -> step.run(context(config, Map.of("id", "..")))).hasMessageContaining("..");
		assertThat(received).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "{{trigger.body.url}}", "http://{{trigger.body.host}}/a", "https://example.com{{trigger.body.x}}",
			"https://api.{{trigger.body.x}}.com/", "{{trigger.body.scheme}}://example.com/", "ftp://example.com/",
			"https://user@example.com/", "https:///a" })
	void theHostMustBeWrittenOut(String url) {
		assertThatThrownBy(() -> step.validate(Map.of("url", url))).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void redirectsAreNotFollowed() {
		assertThatThrownBy(() -> step.run(context(Map.of("url", base + "/redirect"), Map.of())))
				.hasMessageContaining("302");
		assertThat(received).hasSize(1);
	}

	@Test
	void anErrorStatusFailsTheStep() {
		assertThatThrownBy(() -> step.run(context(Map.of("url", base + "/broken"), Map.of())))
				.hasMessageContaining("500");
	}

	@Test
	void anAnswerOverTheLimitFails() {
		assertThatThrownBy(() -> step.run(context(Map.of("url", base + "/big"), Map.of())))
				.hasMessageContaining("larger than");
	}

	@Test
	void theTimeLimitCoversTheWholeAnswer() {
		assertThatThrownBy(() -> step.run(context(Map.of("url", base + "/slow"), Map.of())))
				.hasMessageContaining("no answer within");
	}

	@Test
	void secretsAreSentButNeverKept() throws Exception {
		var secrets = Map.<String, Object>of("TOKEN", "s3cret-value");
		var headers = Map.of("Authorization", "Bearer {{secret.TOKEN}}");

		var result = step.run(context(Map.of("url", base + "/echo", "headers", headers), Map.of(), secrets));

		assertThat(received).singleElement().extracting(Received::auth).isEqualTo("Bearer s3cret-value");
		assertThat(result.output().toString()).doesNotContain("s3cret-value").contains("[secret]");
		assertThatThrownBy(() -> step.run(context(Map.of("url", base + "/broken", "headers", headers), Map.of(), secrets)))
				.hasMessageContaining("[secret]")
				.hasMessageNotContaining("s3cret-value")
				.hasNoCause();
	}

	@Test
	void aSecretInThePathKeepsItsSlashes() throws Exception {
		step.run(context(Map.of("url", base + "/hook/{{secret.PATH}}"), Map.of(), Map.of("PATH", "T1/B2")));

		assertThat(received).singleElement().extracting(Received::uri).isEqualTo("/hook/T1/B2");
	}
}
