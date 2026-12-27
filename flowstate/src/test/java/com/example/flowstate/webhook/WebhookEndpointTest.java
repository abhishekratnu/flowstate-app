package com.example.flowstate.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.WebhookTest;

@WebhookTest
@Import(NoWorker.class)
class WebhookEndpointTest {

	static final String FIRST = "/hooks/test-hook-0000000000000000000000000000000000000001";
	static final String SECOND = "/hooks/test-hook-0000000000000000000000000000000000000002";
	static final int MAX = 1024 * 1024;

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
	}

	@Test
	void validRequestSavesTheExactBodyAndQueuesOneJob() throws Exception {
		var body = "{ \"b\":2,  \"a\":\"é\" }".getBytes(StandardCharsets.UTF_8);

		assertThat(send(FIRST, signed("evt_1", now(), body), body)).isEqualTo(202);

		assertThat(jdbc.sql("select body from webhook_event where workflow = 'first' and event_id = 'evt_1'")
				.query(byte[].class).single()).isEqualTo(body);
		assertThat(jdbc.sql("select task_instance from scheduled_tasks where task_name = 'run-workflow'")
				.query(String.class).single())
				.isEqualTo(jdbc.sql("select id from webhook_event").query(String.class).single());
	}

	@Test
	void sameEventIdAgainIsAcceptedButNotStoredOrQueuedTwice() throws Exception {
		var body = bytes("{}");
		assertThat(send(FIRST, signed("evt_1", now(), body), body)).isEqualTo(202);
		assertThat(send(FIRST, signed("evt_1", now(), body), body)).isEqualTo(202);

		assertCounts(1);
	}

	@Test
	void sameEventIdOnAnotherWorkflowIsItsOwnEvent() throws Exception {
		var body = bytes("{}");
		send(FIRST, signed("evt_1", now(), body), body);
		var headers = headers("evt_1", now(), FakeSender.sign(FakeSender.SECRET_SECOND, "evt_1", now(), body));
		assertThat(send(SECOND, headers, body)).isEqualTo(202);

		assertCounts(2);
	}

	@Test
	void bodyIsNotParsedSoNonJsonIsFine() throws Exception {
		var body = bytes("a=1&b=%zz");
		var headers = signed("evt_1", now(), body);
		headers.put("Content-Type", "application/x-www-form-urlencoded");

		assertThat(send(FIRST, headers, body)).isEqualTo(202);
		assertThat(jdbc.sql("select body from webhook_event").query(byte[].class).single()).isEqualTo(body);
	}

	@Test
	void oneGoodSignatureAmongSeveralIsEnough() throws Exception {
		var body = bytes("{}");
		var headers = signed("evt_1", now(), body);
		headers.put("webhook-signature", "v1,AAAA v2,zzzz " + headers.get("webhook-signature"));

		assertThat(send(FIRST, headers, body)).isEqualTo(202);
	}

	@Test
	void tamperedBodyIsRejected() throws Exception {
		assertRejected(signed("evt_1", now(), bytes("{\"amount\":1}")), bytes("{\"amount\":9}"));
	}

	@Test
	void changedEventIdIsRejected() throws Exception {
		var headers = signed("evt_1", now(), bytes("{}"));
		headers.put("webhook-id", "evt_2");

		assertRejected(headers, bytes("{}"));
	}

	@Test
	void signatureWithAnotherWorkflowsSecretIsRejected() throws Exception {
		var body = bytes("{}");
		assertRejected(headers("evt_1", now(), FakeSender.sign(FakeSender.SECRET_SECOND, "evt_1", now(), body)), body);
	}

	@ParameterizedTest
	@ValueSource(strings = { "webhook-id", "webhook-timestamp", "webhook-signature" })
	void missingHeaderIsRejected(String header) throws Exception {
		var headers = signed("evt_1", now(), bytes("{}"));
		headers.remove(header);

		assertRejected(headers, bytes("{}"));
	}

	@ParameterizedTest
	@ValueSource(longs = { -310, 310 })
	void timestampMoreThanFiveMinutesOffIsRejected(long offset) throws Exception {
		assertRejected(signed("evt_1", now() + offset, bytes("{}")), bytes("{}"));
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void bodyOverOneMegabyteIsRejected(boolean chunked) throws Exception {
		var body = new byte[MAX + 1];

		assertThat(send(FIRST, signed("evt_1", now(), body), body, chunked)).isEqualTo(413);
		assertCounts(0);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void bodyOfExactlyOneMegabyteIsAccepted(boolean chunked) throws Exception {
		var body = new byte[MAX];

		assertThat(send(FIRST, signed("evt_1", now(), body), body, chunked)).isEqualTo(202);
	}

	@Test
	void unknownHookIsNotFound() throws Exception {
		assertThat(send("/hooks/nope", signed("evt_1", now(), bytes("{}")), bytes("{}"))).isEqualTo(404);
		assertCounts(0);
	}

	private void assertRejected(Map<String, String> headers, byte[] body) throws Exception {
		assertThat(send(FIRST, headers, body)).isEqualTo(401);
		assertCounts(0);
	}

	private void assertCounts(long expected) {
		assertThat(jdbc.sql("select count(*) from webhook_event").query(Long.class).single()).isEqualTo(expected);
		assertThat(jdbc.sql("select count(*) from scheduled_tasks").query(Long.class).single()).isEqualTo(expected);
	}

	private static long now() {
		return Instant.now().getEpochSecond();
	}

	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static Map<String, String> signed(String id, long timestamp, byte[] body) throws Exception {
		return headers(id, timestamp, FakeSender.sign(FakeSender.SECRET_FIRST, id, timestamp, body));
	}

	private static Map<String, String> headers(String id, long timestamp, String signature) {
		var headers = new LinkedHashMap<String, String>();
		headers.put("webhook-id", id);
		headers.put("webhook-timestamp", Long.toString(timestamp));
		headers.put("webhook-signature", signature);
		return headers;
	}

	private int send(String path, Map<String, String> headers, byte[] body) throws Exception {
		return send(path, headers, body, false);
	}

	private int send(String path, Map<String, String> headers, byte[] body, boolean chunked) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.POST(chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
						: HttpRequest.BodyPublishers.ofByteArray(body));
		headers.forEach(request::header);
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
		}
	}
}
