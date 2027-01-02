package com.example.flowstate.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.Workflows;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Workflow;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Connecting, using and losing access, with the worker running and a mock provider at the other end. */
@ConnectionTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ConnectionFlowTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	MockProvider provider;

	@Autowired
	EventIntake intake;

	@Autowired
	RunStore runs;

	@Autowired
	Connections connections;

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
		provider.reset();
	}

	// connecting

	@Test
	void theOwnerConnectsAnAppAndNoTokenIsShownOrStoredReadably(CapturedOutput output) throws Exception {
		var url = authorize("shop");
		assertThat(url).startsWith(provider.base() + "/authorize?").contains("scope=read%20write", "prompt=consent",
				"redirect_uri=http://localhost/oauth/callback/mock").doesNotContain("code_verifier");

		callback(provider.allow(url)).andExpect(redirectedUrl("/connections?connected"));

		perform(get("/api/connections")).andExpect(status().isOk())
				.andExpect(jsonPath("$.connections", hasSize(1)))
				.andExpect(jsonPath("$.connections[0].name").value("shop"))
				.andExpect(jsonPath("$.connections[0].app").value("mock"))
				.andExpect(jsonPath("$.connections[0].status").value("connected"))
				.andExpect(content().string(not(containsString("access-"))))
				.andExpect(content().string(not(containsString("refresh-"))));
		var stored = jdbc.sql("select encode(credentials, 'escape') from connection").query(String.class).single();
		assertThat(stored).doesNotContain("access-", "refresh-", "accessToken");
		assertThat(output).doesNotContain("access-", "refresh-", MockProvider.CLIENT_SECRET);
	}

	@Test
	void aCallbackWorksOnce() throws Exception {
		var url = authorize("shop");
		var back = provider.allow(url);
		callback(back).andExpect(redirectedUrl("/connections?connected"));

		callback(back).andExpect(redirectedUrl("/connections?failed=expired"));
		callback(provider.allow(url)).andExpect(redirectedUrl("/connections?failed=expired"));

		assertThat(count("connection")).isOne();
	}

	@Test
	void aCallbackMustBelongToARequestMadeHere() throws Exception {
		callback("/oauth/callback/mock?code=x&state=made-up").andExpect(redirectedUrl("/connections?failed=expired"));
		callback("/oauth/callback/mock?code=x").andExpect(redirectedUrl("/connections?failed=expired"));

		// begun for one app, finished at the address of another
		callback(provider.allow(authorize("a")).replace("/callback/mock", "/callback/generic"))
				.andExpect(redirectedUrl("/connections?failed=expired"));

		var late = provider.allow(authorize("b"));
		jdbc.sql("update oauth_state set expires_at = now() - interval '1 second'").update();
		callback(late).andExpect(redirectedUrl("/connections?failed=expired"));
		assertThat(count("connection")).isZero();
	}

	@Test
	void aCallbackNeedsTheOwnersLogin() throws Exception {
		var back = provider.allow(authorize("shop"));

		mvc.perform(get(URI.create(back))).andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));

		assertThat(count("connection")).isZero();
		callback(back).andExpect(redirectedUrl("/connections?connected"));
	}

	@Test
	void aRefusalConnectsNothing() throws Exception {
		callback(provider.deny(authorize("shop"))).andExpect(redirectedUrl("/connections?failed=denied"));

		provider.refuseWith = "invalid_request";
		callback(provider.allow(authorize("shop"))).andExpect(redirectedUrl("/connections?failed=refused"));
		assertThat(count("connection")).isZero();
	}

	@Test
	void aConnectionCannotStartWithoutAFreeNameOrAKnownApp() throws Exception {
		connect("shop");

		for (var body : List.of("{\"app\": \"mock\", \"name\": \"shop\"}", "{\"app\": \"mock\", \"name\": \" \"}",
				"{\"app\": \"nope\", \"name\": \"x\"}", "{\"app\": \"generic\", \"name\": \"x\"}", "{\"id\": 999999}")) {
			perform(post("/api/connections/authorize").content(body)).andExpect(status().is4xxClientError());
		}
	}

	@Test
	void theListSaysWhatEachAppNeedsWithoutValues() throws Exception {
		perform(get("/api/connections")).andExpect(jsonPath("$.ready").value(true))
				.andExpect(jsonPath("$.apps[?(@.id == 'mock')].kind").value("oauth2"))
				.andExpect(jsonPath("$.apps[?(@.id == 'mock')].callback").value("http://localhost/oauth/callback/mock"))
				.andExpect(jsonPath("$.apps[?(@.id == 'mock')].missing[*]", hasSize(0)))
				.andExpect(jsonPath("$.apps[?(@.id == 'generic')].kind").value("api_key"))
				.andExpect(content().string(not(containsString(MockProvider.CLIENT_SECRET))));
		mvc.perform(get("/api/connections")).andExpect(status().isUnauthorized());
	}

	// using

	@Test
	void aStepSendsTheTokenAndHistoryNeverHoldsIt(CapturedOutput output) throws Exception {
		connect("shop");

		start(call("shop"));

		var run = awaitStatus("succeeded");
		assertThat(provider.calls).singleElement().asString().startsWith("Bearer access-");
		assertThat(runs.steps(run.id()).getFirst().output()).contains("Ada", "[secret]").doesNotContain("access-");
		assertThat(output).doesNotContain("access-", "refresh-");
	}

	@Test
	void aTokenGoesOnlyToTheHostsOfItsApp() throws Exception {
		connect("shop");
		var elsewhere = Map.<String, Object>of("url", "http://localhost:" + URI.create(provider.base()).getPort() + "/api",
				"connection", "shop");

		start(new Workflow.Step("call", "http", elsewhere));

		var run = awaitStatus("parked");
		assertThat(runs.steps(run.id()).getFirst().error()).contains("shop", provider.base());
		assertThat(provider.calls).isEmpty();
	}

	@Test
	void theEditorIsToldAboutAMissingConnectionOrAForeignHost() throws Exception {
		connect("shop");
		var draft = """
				{"name": "w", "trigger": {"type": "manual"},
				 "nodes": [{"id": "a", "type": "http", "config": CONFIG}], "edges": []}""";

		for (var config : List.of(Map.of("url", provider.base() + "/api", "connection", "nope"),
				Map.of("url", "https://example.com/", "connection", "shop"),
				Map.of("url", provider.base() + "/api", "connection", "shop", "headers", Map.of("authorization", "x")))) {
			var created = read(perform(post("/api/workflows").content(draft.replace("CONFIG", json.writeValueAsString(config))))
					.andExpect(status().isCreated()));
			assertThat(created.get("problems")).hasSize(1);
			assertThat(created.get("problems").get(0).get("node").asString()).isEqualTo("a");
			jdbc.sql("delete from workflow").update();
		}
		var fine = Map.of("url", provider.base() + "/api", "connection", "shop");
		perform(post("/api/workflows").content(draft.replace("CONFIG", json.writeValueAsString(fine))))
				.andExpect(jsonPath("$.problems", hasSize(0)));
		perform(get("/api/connections")).andExpect(jsonPath("$.connections[0].usedBy[0]").value("w"));
		perform(get("/api/catalog")).andExpect(jsonPath("$.connections[0]").value("shop"));
	}

	@Autowired
	com.example.flowstate.user.CurrentUser users;

	@Test
	void aTokenThatRanOutIsRenewedOnceEvenWhenManyAskAtTheSameTime() throws Exception {
		provider.expiresIn = 1;
		connect("shop");
		provider.expiresIn = 3600;
		provider.slowness = 200;

		try (var pool = Executors.newFixedThreadPool(5)) {
			var owner = users.ownerId();
			Callable<String> ask = () -> users.<String, Exception>as(owner, () -> connections.access("shop").value());
			var tokens = pool.invokeAll(List.of(ask, ask, ask, ask, ask));
			var first = tokens.getFirst().get();
			for (var token : tokens) {
				assertThat(token.get()).isEqualTo(first);
			}
		}
		assertThat(provider.refreshes).hasValue(1);

		start(call("shop"));
		awaitStatus("succeeded");
		assertThat(provider.refreshes).hasValue(1);
	}

	@Test
	void aTokenWithoutAnEndIsNotRenewed() throws Exception {
		provider.expiresIn = null;
		provider.givesRefreshTokens = false;
		connect("shop");

		start(call("shop"));

		awaitStatus("succeeded");
		assertThat(provider.refreshes).hasValue(0);
	}

	@Test
	void aTokenRefusedEarlyIsRenewedAndTheRequestSentAgain() throws Exception {
		connect("shop");
		provider.accessTokens.clear();

		start(call("shop"));

		var run = awaitStatus("succeeded");
		assertThat(provider.calls).hasSize(2).doesNotHaveDuplicates();
		assertThat(runs.steps(run.id()).getFirst().attempts()).isOne();
	}

	@Test
	void aRequestThatStaysRefusedFailsAfterOneRenewalPerAttempt() throws Exception {
		connect("shop");
		var elsewhere = Map.<String, Object>of("url", provider.base() + "/api", "connection", "shop");
		provider.accessTokens.clear();
		provider.refuseWith = "temporarily_unavailable";

		start(new Workflow.Step("call", "http", elsewhere));

		var run = awaitStatus("parked");
		assertThat(runs.steps(run.id()).getFirst().attempts()).isEqualTo(3);
		assertThat(statusOf("shop")).isEqualTo("connected");
	}

	// losing access

	@Test
	void whenAccessIsWithdrawnRunsPauseAndGoOnAfterReconnecting(CapturedOutput output) throws Exception {
		connect("shop");
		provider.expiresIn = 1;
		connect("bank");
		provider.expiresIn = 3600;
		provider.refuseWith = "invalid_grant";

		start(new Workflow.Step("before", "log", Map.of()), call("bank"));

		var run = awaitStatus("paused");
		var step = runs.steps(run.id()).getLast();
		assertThat(step.status()).isEqualTo("paused");
		assertThat(step.attempts()).isZero();
		assertThat(step.error()).contains("bank");
		await(() -> count("scheduled_tasks") == 0);
		assertThat(statusOf("bank")).isEqualTo("reconnect_needed");
		assertThat(statusOf("shop")).isEqualTo("connected");

		// a later run is not even tried
		var refreshes = provider.refreshes.get();
		start(call("bank"));
		await(() -> runs.latest(2).stream().allMatch(found -> found.status().equals("paused")));
		assertThat(provider.refreshes).hasValue(refreshes);

		provider.refuseWith = null;
		var url = read(perform(post("/api/connections/authorize").content("{\"id\": " + idOf("bank") + "}"))
				.andExpect(status().isOk())).get("url").asString();
		callback(provider.allow(url)).andExpect(redirectedUrl("/connections?connected"));

		await(() -> runs.latest(2).stream().allMatch(found -> found.status().equals("succeeded")));
		assertThat(statusOf("bank")).isEqualTo("connected");
		assertThat(count("connection")).isEqualTo(2);
		assertThat(runs.steps(run.id()).getLast().error()).isNull();
		assertThat(output).doesNotContain("access-", "refresh-");
	}

	/** Its job is there, but not due for an hour. */
	@Test
	void reconnectingAlsoWakesARunThatIsWaitingElsewhere() throws Exception {
		connect("bank");
		withdraw("bank");
		var nodes = List.of(new Graph.Node("pause", "delay", Map.of("for", "1h")),
				new Graph.Node("call", "http", call("bank").with()));
		intake.accept(new Workflow(1000, "w", "unused", "generic", "unused", true, 1, new Graph(nodes, List.of())),
				"evt", new byte[0]);
		awaitStatus("waiting");
		var run = runs.latest(1).getFirst();
		await(() -> stepStatus(run.id(), "call").equals("paused"));

		restore("bank");

		await(() -> stepStatus(run.id(), "call").equals("succeeded"));
		assertThat(stepStatus(run.id(), "pause")).isEqualTo("waiting");
	}

	/** The held step has been passed by, and the worker has not yet put the run aside. */
	@Test
	void reconnectingWhileTheRunIsBeingWorkedOnIsNotMissed() throws Exception {
		connect("bank");
		withdraw("bank");
		provider.slowness = 1000;
		var nodes = List.of(new Graph.Node("call", "http", call("bank").with()),
				new Graph.Node("slow", "http", Map.of("url", provider.base() + "/slow")));
		intake.accept(new Workflow(1000, "w", "unused", "generic", "unused", true, 1, new Graph(nodes, List.of())),
				"evt", new byte[0]);
		await(() -> count("run") == 1 && stepStatus(runs.latest(1).getFirst().id(), "slow").equals("running"));

		restore("bank");

		awaitStatus("succeeded");
	}

	@Test
	void anErrorPathIsNotTakenForAPause() throws Exception {
		connect("bank");
		withdraw("bank");
		var nodes = List.of(call("bank"), new Workflow.Step("sorry", "log", Map.of())).stream()
				.map(step -> new Graph.Node(step.id(), step.type(), step.with())).toList();
		intake.accept(new Workflow(1000, "w", "unused", "generic", "unused", true, 1,
				new Graph(nodes, List.of(new Graph.Edge("call", "sorry", "error")))), "evt", new byte[0]);

		var run = awaitStatus("paused");

		assertThat(runs.steps(run.id())).hasSize(1);
	}

	@Test
	void aTokenThatEndedForGoodNeedsReconnecting() throws Exception {
		provider.expiresIn = 1;
		provider.givesRefreshTokens = false;
		connect("shop");

		start(call("shop"));

		awaitStatus("paused");
		assertThat(statusOf("shop")).isEqualTo("reconnect_needed");
	}

	@Test
	void deletingAConnectionLetsItsPausedRunsFail() throws Exception {
		connect("bank");
		withdraw("bank");
		start(call("bank"));
		awaitStatus("paused");

		perform(delete("/api/connections/" + idOf("bank"))).andExpect(status().isNoContent());

		var run = awaitStatus("parked");
		assertThat(runs.steps(run.id()).getFirst().error()).contains("no connection called bank");
		perform(delete("/api/connections/999999")).andExpect(status().isNotFound());
	}

	// API keys

	@Test
	void anApiKeyIsStoredLockedAndSentOnlyToItsHosts(CapturedOutput output) throws Exception {
		perform(post("/api/connections").content(keyFor("crm", "k3y-one", provider.base(), "Authorization", "Bearer ")))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.hosts[0]").value(provider.base()))
				.andExpect(content().string(not(containsString("k3y-one"))));
		assertThat(jdbc.sql("select encode(credentials, 'escape') from connection").query(String.class).single())
				.doesNotContain("k3y-one");
		provider.accessTokens.add("k3y-one");

		start(call("crm"));

		var run = awaitStatus("succeeded");
		assertThat(provider.calls).containsExactly("Bearer k3y-one");
		assertThat(runs.steps(run.id()).getFirst().output()).doesNotContain("k3y-one");

		perform(put("/api/connections/" + idOf("crm") + "/key").content("{\"key\": \"k3y-two\"}"))
				.andExpect(status().isOk())
				.andExpect(content().string(not(containsString("k3y-two"))));
		assertThat(connections.access("crm").value()).isEqualTo("Bearer k3y-two");
		assertThat(output).doesNotContain("k3y-one", "k3y-two");
	}

	@Test
	void aRefusedKeyFailsTheStepLikeAnyOtherError() throws Exception {
		perform(post("/api/connections").content(keyFor("crm", "wrong-key", provider.base(), "Authorization", "Bearer ")));

		start(call("crm"));

		var run = awaitStatus("parked");
		assertThat(runs.steps(run.id()).getFirst().error()).contains("HTTP 401").doesNotContain("wrong-key");
		assertThat(statusOf("crm")).isEqualTo("connected");
	}

	@ParameterizedTest
	@ValueSource(strings = { "k3y\\nX-Other: 1", "", "k3y é" })
	void aKeyThatCannotBeSentIsRefusedWithoutBeingRepeated(String key) throws Exception {
		perform(post("/api/connections").content(keyFor("crm", key, provider.base(), "Authorization", "")))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(not(containsString("k3y"))));
	}

	@Test
	void anApiKeyNeedsSafeHostsAndAHeaderThatMaySent() throws Exception {
		perform(post("/api/connections").content(keyFor("crm", "k", "http://api.example.com", "Authorization", "")))
				.andExpect(status().isBadRequest());
		perform(post("/api/connections").content(keyFor("crm", "k", "https://api.example.com", "Host", "")))
				.andExpect(status().isBadRequest());
		perform(post("/api/connections").content("{\"app\": \"generic\", \"name\": \"crm\", \"key\": \"k\", \"hosts\": []}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/api/connections").with(user("owner")).contentType(MediaType.APPLICATION_JSON)
				.content(keyFor("crm", "k", "https://api.example.com", "X-Key", ""))).andExpect(status().isForbidden());
		assertThat(count("connection")).isZero();
	}

	// helpers

	private String keyFor(String name, String key, String host, String header, String prefix) {
		return """
				{"app": "generic", "name": "%s", "key": "%s", "hosts": ["%s"], "header": "%s", "prefix": "%s"}"""
				.formatted(name, key, host, header, prefix);
	}

	private Workflow.Step call(String connection) {
		return new Workflow.Step("call", "http", Map.of("url", provider.base() + "/api", "connection", connection));
	}

	private void start(Workflow.Step... steps) {
		intake.accept(Workflows.line(1000, "made-up", steps), "evt_" + System.nanoTime(), new byte[0]);
	}

	private String authorize(String name) throws Exception {
		return read(perform(post("/api/connections/authorize").content("{\"app\": \"mock\", \"name\": \"" + name + "\"}"))
				.andExpect(status().isOk())).get("url").asString();
	}

	private void connect(String name) throws Exception {
		callback(provider.allow(authorize(name))).andExpect(redirectedUrl("/connections?connected"));
	}

	private void withdraw(String name) {
		jdbc.sql("update connection set status = 'reconnect_needed' where name = ?").param(name).update();
	}

	private void restore(String name) throws Exception {
		var url = read(perform(post("/api/connections/authorize").content("{\"id\": " + idOf(name) + "}")))
				.get("url").asString();
		callback(provider.allow(url)).andExpect(redirectedUrl("/connections?connected"));
	}

	private ResultActions callback(String url) throws Exception {
		return mvc.perform(get(URI.create(url)).with(user("owner")));
	}

	private long idOf(String name) {
		return jdbc.sql("select id from connection where name = ?").param(name).query(Long.class).single();
	}

	private String statusOf(String name) {
		return jdbc.sql("select status from connection where name = ?").param(name).query(String.class).single();
	}

	private String stepStatus(long run, String node) {
		return runs.steps(run).stream().filter(step -> step.nodeId().equals(node)).map(RunStore.StepRun::status)
				.findFirst().orElse("");
	}

	private JsonNode read(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).with(user("owner")).with(csrf()));
	}

	private RunStore.Run awaitStatus(String status) {
		await(() -> runs.latest(1).stream().anyMatch(run -> run.status().equals(status)));
		return runs.latest(1).getFirst();
	}

	private static void await(Supplier<Boolean> condition) {
		var deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (!condition.get()) {
			assertThat(Instant.now()).as("timed out waiting").isBefore(deadline);
			try {
				Thread.sleep(20);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
