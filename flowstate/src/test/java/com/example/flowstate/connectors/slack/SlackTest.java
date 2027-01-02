package com.example.flowstate.connectors.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Signing in to Slack, its events, and sending to it, with a mock Slack at the other end. */
@IntegrationTest
@Import(SlackTest.Mock.class)
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = { "FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=",
		// no client secret: the Slack app is registered as a public client
		"FLOWSTATE_OAUTH_SLACK_CLIENT_ID=slack-client", "SLACK_WEBHOOK_SECRET=" + SlackTest.SIGNING,
		"flowstate.retry-delays=10ms,10ms", "db-scheduler.polling-interval=50ms" })
class SlackTest {

	static final String SIGNING = "0123456789abcdef0123456789abcdef";

	@TestConfiguration(proxyBeanMethods = false)
	static class Mock {

		@Bean
		MockSlack mockSlack() {
			return new MockSlack();
		}

		@Bean
		DynamicPropertyRegistrar slackAddress(MockSlack slack) {
			return registry -> registry.add("flowstate.slack.base-url", slack::base);
		}
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	MockSlack slack;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void reset() {
		jdbc.sql("delete from scheduled_tasks").update();
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from connection").update();
		jdbc.sql("delete from oauth_state").update();
		slack.reset();
	}

	// signing in

	@Test
	void signsInWithPkceAndNoClientSecretAndKeepsTheBotToken(CapturedOutput output) throws Exception {
		var url = authorize();
		assertThat(url).startsWith(slack.base() + "/oauth/v2/authorize?").contains("code_challenge=",
				"scope=chat:write,reactions:write,reactions:read,app_mentions:read,channels:history,users:read");

		callback(slack.allow(url), "connected");

		assertThat(slack.exchanges).singleElement().satisfies(sent -> assertThat(sent)
				.containsEntry("client_id", "slack-client").containsKey("code_verifier").doesNotContainKey("client_secret"));
		assertThat(slack.exchangeAuthorizations).containsOnlyNulls();
		assertThat(jdbc.sql("select status from connection").query(String.class).single()).isEqualTo("connected");
		assertThat(output).doesNotContain(MockSlack.TOKEN);
	}

	// events

	@Test
	void answersSlacksAddressCheckEvenWhileTheWorkflowIsOff() throws Exception {
		var hook = workflow(false, sendStep("hi"));
		var body = "{\"type\":\"url_verification\",\"challenge\":\"abc123\",\"token\":\"t\"}";

		var answer = deliver(hook, body, Instant.now(), SIGNING).andExpect(status().isOk()).andReturn().getResponse();

		assertThat(answer.getContentAsString()).isEqualTo("abc123");
		assertThat(answer.getContentType()).startsWith("text/plain");
		assertThat(count("webhook_event")).isZero();
		// only for Slack, and a workflow that is off takes nothing else
		deliver(hook, body, Instant.now(), "f".repeat(32)).andExpect(status().isNotFound());
		deliver(hook, event("Ev1", "hello", ""), Instant.now(), SIGNING).andExpect(status().isNotFound());
	}

	@Test
	void refusesAWrongOrOldSignature() throws Exception {
		var hook = workflow(true, sendStep("hi"));

		deliver(hook, event("Ev1", "hello", ""), Instant.now(), "f".repeat(32)).andExpect(status().isUnauthorized());
		deliver(hook, event("Ev1", "hello", ""), Instant.now().minusSeconds(600), SIGNING)
				.andExpect(status().isUnauthorized());
		assertThat(count("webhook_event")).isZero();
	}

	@Test
	void anEventSentAgainRunsOnce() throws Exception {
		connect();
		var hook = workflow(true, sendStep("You said {{trigger.body.event.text}}"));

		deliver(hook, event("Ev1", "hello", ""), Instant.now(), SIGNING).andExpect(status().isAccepted());
		deliver(hook, event("Ev1", "hello", ""), Instant.now(), SIGNING).andExpect(status().isAccepted());

		await(() -> succeeded() == 1);
		assertThat(count("webhook_event")).isOne();
		assertThat(slack.calls).singleElement().satisfies(call -> {
			assertThat(call.authorization()).isEqualTo("Bearer " + MockSlack.TOKEN);
			assertThat(json.readTree(call.body()).get("text").asString()).isEqualTo("You said hello");
			assertThat(json.readTree(call.body()).get("channel").asString()).isEqualTo("C123");
		});
	}

	// steps

	@Test
	void eventTextIsNotReadAsAnExpression() throws Exception {
		connect();
		var hook = workflow(true, sendStep("{{trigger.body.event.text}}"));

		deliver(hook, event("Ev1", "{{secret.NOPE}}", ""), Instant.now(), SIGNING);

		await(() -> succeeded() == 1);
		assertThat(json.readTree(slack.calls.getFirst().body()).get("text").asString()).isEqualTo("{{secret.NOPE}}");
	}

	@Test
	void anErrorInA200AnswerFailsTheStep() throws Exception {
		connect();
		slack.refuseWith = "channel_not_found";

		deliver(workflow(true, sendStep("hi")), event("Ev1", "x", ""), Instant.now(), SIGNING);

		await(() -> runIs("parked"));
		assertThat(stepError()).contains("channel_not_found").doesNotContain(MockSlack.TOKEN);
	}

	@Test
	void withdrawnAccessPausesTheRunAndAsksToReconnect() throws Exception {
		connect();
		slack.refuseWith = "token_revoked";

		deliver(workflow(true, sendStep("hi")), event("Ev1", "x", ""), Instant.now(), SIGNING);

		await(() -> runIs("paused"));
		assertThat(jdbc.sql("select status from connection").query(String.class).single()).isNotEqualTo("connected");
	}

	@Test
	void addingAReactionTwiceIsNotAFailure() throws Exception {
		connect();
		slack.refuseWith = "already_reacted";
		var react = Map.<String, Object>of("id", "react", "type", "slack-add-reaction", "with",
				Map.of("connection", "slack", "channel", "C123", "timestamp", "1.2", "name", ":eyes:"));

		deliver(workflow(true, react), event("Ev1", "x", ""), Instant.now(), SIGNING);

		await(() -> succeeded() == 1);
		assertThat(json.readTree(slack.calls.getFirst().body()).get("name").asString()).isEqualTo("eyes");
	}

	@Test
	void undoSaysAMessageCannotBeTakenBack() throws Exception {
		connect();
		deliver(workflow(true, sendStep("hi")), event("Ev1", "x", ""), Instant.now(), SIGNING);
		await(() -> succeeded() == 1);
		var run = jdbc.sql("select id from run").query(Long.class).single();

		var preview = perform(get("/api/runs/" + run + "/undo")).andReturn().getResponse().getContentAsString();

		assertThat(preview).contains("send", "cannot be undone");
	}

	// templates

	@Test
	void theTemplatesRunAndDoNotAnswerBots() throws Exception {
		connect();
		var replyHook = fromTemplate("slack-reply-mention", Map.of("connection", "slack", "reply", "Hello!"));
		var forwardHook = fromTemplate("slack-forward-messages", Map.of("connection", "slack", "channel", "C999"));

		deliver(replyHook, event("Ev1", "hi", ""), Instant.now(), SIGNING).andExpect(status().isAccepted());
		deliver(forwardHook, event("Ev2", "news", ""), Instant.now(), SIGNING).andExpect(status().isAccepted());
		await(() -> succeeded() == 2);
		assertThat(slack.calls).hasSize(2);

		deliver(replyHook, event("Ev3", "hi", ",\"bot_id\":\"B1\""), Instant.now(), SIGNING);
		deliver(forwardHook, event("Ev4", "news", ",\"bot_id\":\"B1\""), Instant.now(), SIGNING);
		deliver(forwardHook, event("Ev5", "edited", ",\"subtype\":\"message_changed\""), Instant.now(), SIGNING);
		await(() -> succeeded() == 5);
		assertThat(slack.calls).hasSize(2);
	}

	// helpers

	private static Map<String, Object> sendStep(String text) {
		return Map.of("id", "send", "type", "slack-send-message", "with",
				Map.of("connection", "slack", "channel", "{{trigger.body.event.channel}}", "text", text));
	}

	private static String event(String id, String text, String more) {
		return """
				{"type":"event_callback","event_id":"%s","event":{"type":"message","channel":"C123","ts":"1.2","text":"%s"%s}}"""
				.formatted(id, text, more);
	}

	/** @return the address its events go to */
	private String workflow(boolean enabled, Map<String, Object> step) throws Exception {
		if (count("connection") == 0) {
			connect();
		}
		var draft = new LinkedHashMap<String, Object>();
		draft.put("name", "w" + count("workflow"));
		draft.put("connector", "slack");
		draft.put("secretEnv", "SLACK_WEBHOOK_SECRET");
		var node = new LinkedHashMap<>(step);
		node.put("config", node.remove("with"));
		draft.put("nodes", java.util.List.of(node));
		draft.put("edges", java.util.List.of());
		var created = read(perform(post("/api/workflows").content(json.writeValueAsString(draft)))
				.andExpect(status().isCreated()));
		if (enabled) {
			enable(created);
		}
		return created.get("hookPath").asString();
	}

	private String fromTemplate(String template, Map<String, String> values) throws Exception {
		var created = read(perform(post("/api/templates/" + template).content(json.writeValueAsString(Map.of("name",
				template, "connector", "slack", "secretEnv", "SLACK_WEBHOOK_SECRET", "values", values))))
				.andExpect(status().isCreated()));
		assertThat(created.get("problems")).isEmpty();
		enable(created);
		return created.get("hookPath").asString();
	}

	private void enable(JsonNode created) throws Exception {
		perform(post("/api/workflows/" + created.get("id").asLong() + "/enable")).andExpect(status().isOk());
	}

	private ResultActions deliver(String hook, String body, Instant at, String secret) throws Exception {
		var timestamp = Long.toString(at.getEpochSecond());
		return mvc.perform(post(hook).contentType(MediaType.APPLICATION_JSON).content(body)
				.header("X-Slack-Request-Timestamp", timestamp)
				.header("X-Slack-Signature", sign(secret, timestamp, body)));
	}

	private static String sign(String secret, String timestamp, String body) throws GeneralSecurityException {
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return "v0=" + HexFormat.of()
				.formatHex(mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
	}

	private String authorize() throws Exception {
		return read(perform(post("/api/connections/authorize").content("{\"app\":\"slack\",\"name\":\"slack\"}"))
				.andExpect(status().isOk())).get("url").asString();
	}

	private void connect() throws Exception {
		callback(slack.allow(authorize()), "connected");
	}

	private void callback(String back, String outcome) throws Exception {
		var answer = mvc.perform(get(URI.create(back)).with(user("owner"))).andReturn().getResponse();
		assertThat(answer.getRedirectedUrl()).isEqualTo("/connections?" + outcome);
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.with(user("owner")).with(csrf()).contentType(MediaType.APPLICATION_JSON));
	}

	private JsonNode read(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}

	private long succeeded() {
		return jdbc.sql("select count(*) from run where status = 'succeeded'").query(Long.class).single();
	}

	private boolean runIs(String wanted) {
		return jdbc.sql("select count(*) from run where status = ?").param(wanted).query(Long.class).single() == 1;
	}

	private String stepError() {
		return jdbc.sql("select error from run_step where error is not null").query(String.class).single();
	}

	private static void await(Supplier<Boolean> condition) {
		var until = Instant.now().plus(Duration.ofSeconds(20));
		while (!condition.get()) {
			assertThat(Instant.now()).as("waited too long").isBefore(until);
			try {
				Thread.sleep(20);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}
}
