package com.example.flowstate.connectors.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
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
import com.example.flowstate.connector.Hmac;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Each account connects its own GitHub, and that app's events start its workflows and no one else's. */
@IntegrationTest
@Import(GithubAppTest.Mock.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "FLOWSTATE_GITHUB_APP_SLUG=flowstate-test",
		"FLOWSTATE_GITHUB_APP_CLIENT_ID=gh-client", "FLOWSTATE_GITHUB_APP_CLIENT_SECRET=gh-secret",
		"FLOWSTATE_GITHUB_APP_SIGNING_SECRET=" + GithubAppTest.SIGNING, "db-scheduler.polling-interval=50ms" })
class GithubAppTest {

	static final String SIGNING = "0123456789abcdef0123456789abcdef";
	private static final String ANN = "ann@example.com";
	private static final String BOB = "bob@example.com";

	@TestConfiguration(proxyBeanMethods = false)
	static class Mock {

		@Bean
		MockGitHub mockGitHub() {
			return new MockGitHub();
		}

		@Bean
		DynamicPropertyRegistrar githubAddress(MockGitHub github) {
			return registry -> {
				registry.add("flowstate.github.web-url", github::base);
				registry.add("flowstate.github.api-url", github::base);
			};
		}
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	MockGitHub github;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void twoUsers() {
		jdbc.sql("delete from scheduled_tasks").update();
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from app_user where not owner").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from app_installation").update();
		jdbc.sql("delete from install_state").update();
		jdbc.sql("insert into app_user (login, password_hash) values (?, 'x'), (?, 'x')").params(ANN, BOB).update();
		github.reset();
	}

	// connecting

	@Test
	void keepsOnlyWhatTheUserOwns() throws Exception {
		github.install(1, 100, "ann", "User");
		github.install(2, 555, "acme", "Organization");
		github.install(3, 556, "other-org", "Organization");
		github.install(4, 999, "someone-else", "User");
		github.roles.put("acme", "admin");
		github.roles.put("other-org", "member");

		var url = start(ANN);
		assertThat(url).startsWith(github.base() + "/login/oauth/authorize?").contains("client_id=gh-client",
				"code_challenge=", "code_challenge_method=S256", "state=");
		assertThat(back(ANN, github.allow(url))).endsWith("/connections?connected");

		assertThat(accounts(ANN)).containsExactlyInAnyOrder("ann", "acme");
		assertThat(accounts(BOB)).isEmpty();
		assertThat(github.exchanges).singleElement().satisfies(sent -> assertThat(sent)
				.containsEntry("client_id", "gh-client").containsEntry("client_secret", "gh-secret"));
	}

	@Test
	void asksToInstallTheAppWhenItIsNotYetAndGivesUpAfterThat() throws Exception {
		assertThat(back(ANN, github.allow(start(ANN))))
				.isEqualTo(github.base() + "/apps/flowstate-test/installations/new");

		// GitHub sends the browser back after installing, with nothing to be trusted
		var again = back(ANN, Map.of("installation_id", "77", "setup_action", "install"));
		assertThat(again).startsWith(github.base() + "/login/oauth/authorize?");
		assertThat(accounts(ANN)).isEmpty();

		assertThat(back(ANN, github.allow(again))).endsWith("/connections?failed=none");
	}

	@Test
	void aSignInIsFinishedOnceAndOnlyByWhoBeganIt() throws Exception {
		github.install(1, 100, "ann", "User");
		var query = github.allow(start(ANN));

		assertThat(back(BOB, query)).endsWith("/connections?failed=expired");
		assertThat(back(ANN, query)).endsWith("/connections?connected");
		assertThat(back(ANN, query)).endsWith("/connections?failed=expired");
		assertThat(accounts(BOB)).isEmpty();
	}

	@Test
	void signingInAgainDropsWhatIsNoLongerTheirs() throws Exception {
		github.install(1, 100, "ann", "User");
		github.install(2, 555, "acme", "Organization");
		github.roles.put("acme", "admin");
		connect(ANN);

		github.roles.put("acme", "member");
		connect(ANN);

		assertThat(accounts(ANN)).containsExactly("ann");
	}

	@Test
	void disconnecting() throws Exception {
		connectAnn();
		var id = installations(ANN).get(0).get("id").asLong();

		as(BOB, delete("/api/installations/" + id)).andExpect(status().isNotFound());
		as(ANN, delete("/api/installations/" + id)).andExpect(status().isNoContent());

		assertThat(accounts(ANN)).isEmpty();
	}

	// workflows

	@Test
	void cannotBeSwitchedOnBeforeConnecting() throws Exception {
		var id = create(ANN, "w", List.of());

		as(ANN, post("/api/workflows/" + id + "/enable")).andExpect(status().isBadRequest());

		connectAnn();
		as(ANN, post("/api/workflows/" + id + "/enable")).andExpect(status().isOk());
	}

	@Test
	void anUnknownEventNameIsRefused() throws Exception {
		connectAnn();
		var id = create(ANN, "w", List.of("no_such_event"));

		as(ANN, post("/api/workflows/" + id + "/enable")).andExpect(status().isBadRequest());
	}

	@Test
	void anEventStartsItsOwnersWorkflowsAndNoOneElses() throws Exception {
		connectAnn();
		github.userId = 200;
		github.login = "bob";
		github.installations.clear();
		github.install(9, 200, "bob", "User");
		connect(BOB);
		enabled(ANN, "all", List.of());
		enabled(ANN, "issues only", List.of("issues"));
		enabled(ANN, "pushes only", List.of("push"));
		enabled(BOB, "bobs", List.of());

		send("issues", issue(1, "Broken")).andExpect(status().isAccepted());
		send("issues", issue(1, "Broken")).andExpect(status().isAccepted());

		await(() -> succeeded() == 2);
		assertThat(ran()).containsExactlyInAnyOrder("all", "issues only");
		assertThat(outputs()).allSatisfy(output -> assertThat(output).contains("issues: Broken"));
	}

	@Test
	void aWorkflowThatIsOffRunsNothingButCanCaptureASample() throws Exception {
		connectAnn();
		var id = create(ANN, "w", List.of());

		send("issues", issue(1, "before")).andExpect(status().isAccepted());
		as(ANN, post("/api/workflows/" + id + "/listen")).andExpect(status().isOk());
		send("issues", issue(2, "while listening")).andExpect(status().isAccepted());

		assertThat(count("webhook_event")).isZero();
		var sample = read(ANN, get("/api/workflows/" + id + "/sample"));
		assertThat(sample.get("body").asString()).contains("while listening");
		assertThat(sample.get("event").asString()).isEqualTo("issues");

		// a test run sees the event's name too
		as(ANN, post("/api/workflows/" + id + "/test-run")).andExpect(status().isCreated());
		await(() -> succeeded() == 1);
		assertThat(outputs()).singleElement().asString().contains("issues: while listening");
	}

	// the event address

	@Test
	void refusesWhatGitHubDidNotSign() throws Exception {
		connectAnn();
		enabled(ANN, "w", List.of());

		deliver("issues", issue(1, "x"), "f".repeat(32)).andExpect(status().isUnauthorized());
		mvc.perform(post("/hooks/app/nothing").content("{}")).andExpect(status().isNotFound());
		mvc.perform(post("/hooks/app/github").content(new byte[1024 * 1024 + 1]))
				.andExpect(status().isContentTooLarge());

		assertThat(count("webhook_event")).isZero();
	}

	@Test
	void aPingStartsNothing() throws Exception {
		connectAnn();
		enabled(ANN, "w", List.of());

		send("ping", "{\"zen\":\"x\",\"hook_id\":1}").andExpect(status().isAccepted());

		assertThat(count("webhook_event")).isZero();
	}

	@Test
	void uninstallingAndSuspendingStopEvents() throws Exception {
		connectAnn();
		enabled(ANN, "w", List.of());

		send("installation", lifecycle("suspend"));
		send("issues", issue(1, "while suspended"));
		assertThat(count("webhook_event")).isZero();

		send("installation", lifecycle("unsuspend"));
		send("issues", issue(2, "after"));
		await(() -> succeeded() == 1);

		send("installation", lifecycle("deleted"));
		assertThat(accounts(ANN)).isEmpty();
	}

	@Test
	void theTriggerSurvivesExportAndImport() throws Exception {
		var id = create(ANN, "w", List.of("issues", "push"));
		var yaml = as(ANN, get("/api/workflows/" + id + "/export")).andReturn().getResponse().getContentAsString();

		assertThat(yaml).contains("connector: github", "type: app", "issues", "push").doesNotContain("secret-env");
		as(ANN, post("/api/workflows/import").contentType("application/yaml").content(yaml))
				.andExpect(status().isOk());
		var trigger = read(ANN, get("/api/workflows/" + id)).get("trigger");
		assertThat(trigger.get("events").toString()).isEqualTo("[\"issues\",\"push\"]");
	}

	// helpers

	private String start(String who) throws Exception {
		return read(who, post("/api/installations").contentType(MediaType.APPLICATION_JSON)
				.content("{\"app\":\"github\"}")).get("url").asString();
	}

	/** @return where the browser is sent on to */
	private String back(String who, Map<String, String> query) throws Exception {
		var request = get("/oauth/callback/github");
		query.forEach(request::queryParam);
		return as(who, request).andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
	}

	private void connect(String who) throws Exception {
		assertThat(back(who, github.allow(start(who)))).endsWith("?connected");
	}

	private void connectAnn() throws Exception {
		github.install(1, 100, "ann", "User");
		connect(ANN);
	}

	private JsonNode installations(String who) throws Exception {
		return read(who, get("/api/installations")).get("apps").get(0).get("installations");
	}

	private List<String> accounts(String who) throws Exception {
		return installations(who).valueStream().map(found -> found.get("account").asString()).toList();
	}

	private long create(String who, String name, List<String> events) throws Exception {
		var draft = new LinkedHashMap<String, Object>();
		draft.put("name", name);
		draft.put("connector", "github");
		draft.put("trigger", Map.of("type", "app", "events", events));
		draft.put("nodes", List.of(Map.of("id", "say", "type", "set",
				"config", Map.of("text", "{{trigger.event}}: {{trigger.body.issue.title}}"))));
		draft.put("edges", List.of());
		return read(who, post("/api/workflows").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(draft))).get("id").asLong();
	}

	private void enabled(String who, String name, List<String> events) throws Exception {
		as(who, post("/api/workflows/" + create(who, name, events) + "/enable")).andExpect(status().isOk());
	}

	private static String issue(int number, String title) {
		return """
				{"action":"opened","installation":{"id":1},"issue":{"number":%d,"title":"%s"}}""".formatted(number, title);
	}

	private static String lifecycle(String action) {
		return "{\"action\":\"%s\",\"installation\":{\"id\":1}}".formatted(action);
	}

	private ResultActions send(String event, String body) throws Exception {
		return deliver(event, body, SIGNING);
	}

	private ResultActions deliver(String event, String body, String secret) throws Exception {
		var bytes = body.getBytes(StandardCharsets.UTF_8);
		return mvc.perform(post("/hooks/app/github").content(bytes).header("X-GitHub-Event", event)
				.header("X-Hub-Signature-256", "sha256=" + HexFormat.of().formatHex(Hmac.sha256(secret, bytes))));
	}

	private ResultActions as(String who, MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.with(user(who)).with(csrf()));
	}

	private JsonNode read(String who, MockHttpServletRequestBuilder request) throws Exception {
		var answer = as(who, request).andReturn().getResponse();
		assertThat(answer.getStatus()).as(answer.getContentAsString()).isLessThan(300);
		return json.readTree(answer.getContentAsString());
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}

	private long succeeded() {
		return jdbc.sql("select count(*) from run where status = 'succeeded'").query(Long.class).single();
	}

	private List<String> ran() {
		return jdbc.sql("select workflow from webhook_event").query(String.class).list();
	}

	private List<String> outputs() {
		return jdbc.sql("select output::text from run_step").query(String.class).list();
	}

	private static void await(Supplier<Boolean> done) {
		var until = Instant.now().plus(Duration.ofSeconds(20));
		while (!done.get()) {
			assertThat(Instant.now()).as("timed out").isBefore(until);
			try {
				Thread.sleep(25);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}
}
