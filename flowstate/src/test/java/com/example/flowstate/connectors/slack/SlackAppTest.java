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
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One Slack app for everyone: its events start the workflows of whoever connected that workspace. */
@IntegrationTest
@Import({ SlackTest.Mock.class, NoWorker.class })
@AutoConfigureMockMvc
@TestPropertySource(properties = { "FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=",
		"FLOWSTATE_OAUTH_SLACK_CLIENT_ID=slack-client", "SLACK_WEBHOOK_SECRET=" + SlackTest.SIGNING })
class SlackAppTest {

	private static final String ANN = "ann@example.com";
	private static final String BOB = "bob@example.com";

	@Autowired
	MockMvc mvc;

	@Autowired
	MockSlack slack;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void twoUsers() {
		jdbc.sql("delete from app_user where not owner").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from connection").update();
		jdbc.sql("delete from app_installation").update();
		jdbc.sql("insert into app_user (login, password_hash) values (?, 'x'), (?, 'x')").params(ANN, BOB).update();
		slack.reset();
	}

	@Test
	void connectingByAnAdminAlsoConnectsTheWorkspacesEvents() throws Exception {
		assertThat(connect(ANN, "T1")).isEqualTo("/connections?connected");

		var app = read(ANN, get("/api/installations")).get("apps");
		assertThat(app.toString()).contains("Test T1", "\"connects\":true");
		assertThat(read(BOB, get("/api/installations")).toString()).doesNotContain("Test T1");
		assertThat(read(ANN, get("/api/catalog")).get("appTriggers").toString())
				.contains("app_mention", "message", "reaction_added", "Test T1");
	}

	/** Events show everything the bot sees, which an ordinary member may not. */
	@Test
	void anOrdinaryMemberCanSendButGetsNoEvents() throws Exception {
		slack.admin = false;

		assertThat(connect(ANN, "T1")).isEqualTo("/connections?connected&noevents");

		assertThat(count("connection")).isOne();
		assertThat(count("app_installation")).isZero();
	}

	@Test
	void answersSlacksAddressCheck() throws Exception {
		var body = "{\"type\":\"url_verification\",\"challenge\":\"abc123\"}";

		var answer = deliver(body, SlackTest.SIGNING).andExpect(status().isOk()).andReturn().getResponse();

		assertThat(answer.getContentAsString()).isEqualTo("abc123");
		deliver(body, "f".repeat(32)).andExpect(status().isUnauthorized());
	}

	@Test
	void anEventStartsOnlyTheWorkflowsOfThoseWhoConnectedThatWorkspace() throws Exception {
		connect(ANN, "T1");
		connect(BOB, "T2");
		workflow(ANN, "ann messages", "message");
		workflow(ANN, "ann mentions", "app_mention");
		workflow(BOB, "bob messages", "message");

		deliver(event("Ev1", "T1", "{\"type\":\"message\",\"channel_type\":\"channel\",\"text\":\"hi\"}"),
				SlackTest.SIGNING).andExpect(status().isAccepted());
		// sent again, as Slack does when it hears nothing
		deliver(event("Ev1", "T1", "{\"type\":\"message\",\"channel_type\":\"channel\",\"text\":\"hi\"}"),
				SlackTest.SIGNING).andExpect(status().isAccepted());

		assertThat(started()).containsExactly("ann messages");
	}

	@Test
	void whatTheBotItselfDidAndPrivateMessagesStartNothing() throws Exception {
		connect(ANN, "T1");
		workflow(ANN, "all", null);

		var n = 0;
		for (var event : List.of("{\"type\":\"message\",\"bot_id\":\"B1\"}",
				"{\"type\":\"app_mention\",\"bot_id\":\"B1\"}", "{\"type\":\"message\",\"subtype\":\"message_changed\"}",
				"{\"type\":\"message\",\"channel_type\":\"im\"}", "{\"type\":\"message\",\"channel_type\":\"group\"}",
				"{\"type\":\"reaction_added\",\"user\":\"U0BOT\"}", "{\"type\":\"something_else\"}")) {
			deliver(event("Ev" + n++, "T1", event), SlackTest.SIGNING).andExpect(status().isAccepted());
		}
		assertThat(started()).isEmpty();

		deliver(event("Ev9", "T1", "{\"type\":\"reaction_added\",\"user\":\"U2\"}"), SlackTest.SIGNING);
		assertThat(started()).containsExactly("all");
	}

	@Test
	void removingTheAppFromTheWorkspaceEndsItsEvents() throws Exception {
		connect(ANN, "T1");

		deliver(event("Ev1", "T1", "{\"type\":\"app_uninstalled\"}"), SlackTest.SIGNING)
				.andExpect(status().isAccepted());

		assertThat(count("app_installation")).isZero();
	}

	/** @return where the browser ends up */
	private String connect(String who, String team) throws Exception {
		slack.team = team;
		var url = read(who, post("/api/connections/authorize").contentType(MediaType.APPLICATION_JSON)
				.content("{\"app\":\"slack\",\"name\":\"slack\"}")).get("url").asString();
		return mvc.perform(get(URI.create(slack.allow(url))).with(user(who))).andReturn().getResponse()
				.getRedirectedUrl();
	}

	private void workflow(String who, String name, String event) throws Exception {
		var trigger = event == null ? Map.of("type", "app") : Map.of("type", "app", "events", List.of(event));
		var draft = json.writeValueAsString(Map.of("name", name, "connector", "slack", "trigger", trigger, "nodes",
				List.of(Map.of("id", "a", "type", "log", "config", Map.of(), "position", Map.of("x", 0, "y", 0))),
				"edges", List.of()));
		var id = read(who, post("/api/workflows").contentType(MediaType.APPLICATION_JSON).content(draft)).get("id")
				.asLong();
		as(who, post("/api/workflows/" + id + "/enable")).andExpect(status().isOk());
	}

	private static String event(String id, String team, String event) {
		return """
				{"type":"event_callback","event_id":"%s","team_id":"%s","authorizations":[{"user_id":"U0BOT"}],
				"event":%s}""".formatted(id, team, event);
	}

	private List<String> started() {
		return jdbc.sql("select workflow from webhook_event order by id").query(String.class).list();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}

	private ResultActions deliver(String body, String secret) throws Exception {
		var timestamp = Long.toString(Instant.now().getEpochSecond());
		return mvc.perform(post("/hooks/app/slack").contentType(MediaType.APPLICATION_JSON).content(body)
				.header("X-Slack-Request-Timestamp", timestamp)
				.header("X-Slack-Signature", sign(secret, timestamp, body)));
	}

	private static String sign(String secret, String timestamp, String body) throws GeneralSecurityException {
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return "v0=" + HexFormat.of()
				.formatHex(mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
	}

	private ResultActions as(String who, MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.with(user(who)).with(csrf()));
	}

	private JsonNode read(String who, MockHttpServletRequestBuilder request) throws Exception {
		return json.readTree(as(who, request).andReturn().getResponse().getContentAsString());
	}
}
