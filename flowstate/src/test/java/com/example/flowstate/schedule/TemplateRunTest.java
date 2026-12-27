package com.example.flowstate.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The scheduled templates, run for real by the worker against a local server. */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "flowstate.retry-delays=10ms", "spring.mail.host=localhost",
		"flowstate.mail.from=flowstate@example.com" })
class TemplateRunTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@MockitoBean
	JavaMailSender mail;

	private HttpServer site;
	private String url;

	@BeforeEach
	void startSite() throws IOException {
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		site = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		site.createContext("/items", exchange -> {
			var body = "[{\"title\": \"first\"}, {\"title\": \"second\"}]".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		site.createContext("/broken", exchange -> {
			exchange.sendResponseHeaders(500, -1);
			exchange.close();
		});
		site.start();
		url = "http://127.0.0.1:" + site.getAddress().getPort();
		when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
	}

	@AfterEach
	void stopSite() {
		site.stop(0);
	}

	@Test
	void theDailyDigestIsSentByItsScheduleWithOneLinePerItem() throws Exception {
		var id = use("daily-digest", Map.of("url", url + "/items", "field", "title", "to", "me@example.com",
				"cron", "0 9 * * *", "timeZone", "UTC"));
		ok(post("/api/workflows/" + id + "/enable"));

		jdbc.sql("update workflow_schedule set next_at = now() - interval '1 second'").update();

		assertThat(lastRunStatus()).isEqualTo("succeeded");
		assertThat(sentText()).contains("- first\n- second");
	}

	@Test
	void theUptimeCheckWritesWhenTheAddressFails() throws Exception {
		var id = use("uptime-check", Map.of("url", url + "/broken", "to", "me@example.com",
				"cron", "*/5 * * * *", "timeZone", "UTC"));

		ok(post("/api/workflows/" + id + "/run"));

		assertThat(lastRunStatus()).isEqualTo("succeeded");
		assertThat(sentText()).contains("500");
	}

	@Test
	void theUptimeCheckIsQuietWhenTheAddressAnswers() throws Exception {
		var id = use("uptime-check", Map.of("url", url + "/items", "to", "me@example.com",
				"cron", "*/5 * * * *", "timeZone", "UTC"));

		ok(post("/api/workflows/" + id + "/run"));

		assertThat(lastRunStatus()).isEqualTo("succeeded");
		assertThat(jdbc.sql("select count(*) from run_step where node_id = 'alert'").query(Long.class).single())
				.isZero();
	}

	private long use(String template, Map<String, String> values) throws Exception {
		return ok(post("/api/templates/" + template).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", template, "values", values)))).get("id").asLong();
	}

	private String sentText() throws Exception {
		var sent = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mail, atLeastOnce()).send(sent.capture());
		return sent.getValue().getContent().toString().replace("\r\n", "\n");
	}

	private String lastRunStatus() throws Exception {
		var until = Instant.now().plus(Duration.ofSeconds(20));
		String status = null;
		while (Instant.now().isBefore(until)) {
			var runs = ok(get("/api/runs"));
			var newest = runs.isEmpty() ? null : runs.get(0);
			status = newest == null ? null : newest.get("status").asString();
			if ("succeeded".equals(status) || "parked".equals(status)) {
				break;
			}
			Thread.sleep(100);
		}
		return status;
	}

	private JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
		var response = mvc.perform(request.with(user("owner")).with(csrf())).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 201);
		return json.readTree(response.getContentAsString());
	}
}
