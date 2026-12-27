package com.example.flowstate.undo;

import static com.example.flowstate.waiting.WaitTests.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.maintenance.OldEventsAccess;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;
import com.example.flowstate.workflow.Validator;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs that made requests to a stand-in, and are then undone. */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "flowstate.retry-delays=10ms", "db-scheduler.polling-interval=50ms",
		"PAY_WEBHOOK_SECRET=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=",
		"FLOWSTATE_SECRET_API=" + UndoTest.SECRET,
		"FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=" })
class UndoTest {

	static final String SECRET = "sk-very-secret-value";

	private static HttpServer server;
	private static String base;
	/** "METHOD /path" of every request, in order. */
	private static final List<String> SEEN = new CopyOnWriteArrayList<>();
	private static final Map<String, Integer> ANSWERS = new ConcurrentHashMap<>();

	@BeforeAll
	static void standIn() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			var path = exchange.getRequestURI().getPath();
			var request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			SEEN.add(exchange.getRequestMethod() + " " + path);
			var status = ANSWERS.getOrDefault(exchange.getRequestMethod() + " " + path, 200);
			// what was created is named after what was asked for; a refusal repeats the credentials
			var name = request.replaceAll("[^A-Za-z0-9]", "").replace("name", "");
			var body = (status == 200 ? "{\"id\":\"" + (name.isEmpty() ? "x" : name) + "\",\"empty\":null}"
					: "refused " + exchange.getRequestHeaders().getFirst("Authorization"))
					.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", status == 200 ? "application/json" : "text/plain");
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		base = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterAll
	static void stop() {
		server.stop(0);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@Autowired
	EventIntake intake;

	@Autowired
	WorkflowService workflows;

	@Autowired
	Validator validator;

	@Autowired
	Undoer undoer;

	@Autowired
	org.springframework.context.ApplicationContext context;

	@BeforeEach
	void reset() {
		jdbc.sql("delete from scheduled_tasks where not picked").update();
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from connection").update();
		SEEN.clear();
		ANSWERS.clear();
	}

	@Test
	void thePreviewSendsNothingAndConfirmingUndoesNewestFirst() throws Exception {
		var run = run("succeeded", create("a", "one"), create("b", "two"), new Node("note", "log"),
				new Node("plain", "http", Map.of("url", base + "/plain")));
		SEEN.clear();

		var preview = view(run);
		assertThat(preview.get("available").asBoolean()).isTrue();
		assertThat(preview.get("status").isNull()).isTrue();
		assertThat(states(preview)).containsExactly("plain:cant", "b:pending", "a:pending");
		assertThat(preview.get("items").get(1).get("url").asString()).isEqualTo(base + "/things/two");
		assertThat(preview.get("items").get(0).get("note").asString()).contains("no undo request");
		assertThat(SEEN).isEmpty();

		confirm(run);
		awaitUndo(run, "done");

		assertThat(SEEN).containsExactly("DELETE /things/two", "DELETE /things/one");
		var record = view(run).get("record");
		assertThat(record.toString()).contains("\"who\":\"owner\"", "DELETE " + base + "/things/one");
		assertThat(record.get(0).get("at").asString()).isNotEmpty();
	}

	@Test
	void everyItemOfALoopIsUndoneLastFirst() throws Exception {
		var item = new Node("each", "http", Map.of("url", base + "/things",
				"body", Map.of("name", "{{loop.item}}"),
				"undo", Map.of("method", "DELETE", "url", base + "/things/{{output.body.id}}/{{loop.index}}")));
		var draft = new WorkflowDraft("loop", "generic", "PAY_WEBHOOK_SECRET",
				List.of(new Node("all", "loop", Map.of("over", "{{trigger.body.names}}")), item),
				List.of(new Edge("all", "each", "each")));
		var run = finish(workflows.create(draft), "{\"names\":[\"x\",\"y\",\"z\"]}", "succeeded");
		SEEN.clear();

		confirm(run);
		awaitUndo(run, "done");

		assertThat(SEEN).containsExactly("DELETE /things/z/2", "DELETE /things/y/1", "DELETE /things/x/0");
	}

	@Test
	void confirmingTwiceSendsEachRequestOnce() throws Exception {
		var run = run("succeeded", create("a", "one"));
		SEEN.clear();

		confirm(run);
		confirm(run);
		awaitUndo(run, "done");
		confirm(run);
		Thread.sleep(300);

		assertThat(SEEN).containsExactly("DELETE /things/one");
	}

	@Test
	void aRefusalStopsAndCanBeTriedAgainWithoutRepeatingWhatWasDone() throws Exception {
		var run = run("succeeded", create("a", "one"), create("b", "two"), create("c", "three"));
		SEEN.clear();
		ANSWERS.put("DELETE /things/two", 409);

		confirm(run);
		awaitUndo(run, "stopped");

		var stopped = view(run);
		assertThat(states(stopped)).containsExactly("c:done", "b:failed", "a:pending");
		assertThat(stopped.get("items").get(1).get("note").asString()).contains("HTTP 409");

		ANSWERS.clear();
		var action = stopped.get("items").get(1).get("id").asLong();
		decide(run, action, "send-again");
		// a second click changes nothing
		decide(run, action, "send-again");
		awaitUndo(run, "done");

		assertThat(SEEN).containsExactly("DELETE /things/three", "DELETE /things/two", "DELETE /things/two",
				"DELETE /things/one");
	}

	@Test
	void anAnswerThatLeavesItOpenIsUnknownAndTheOwnerSays() throws Exception {
		var run = run("succeeded", create("a", "one"), create("b", "two"));
		SEEN.clear();
		ANSWERS.put("DELETE /things/two", 500);

		confirm(run);
		awaitUndo(run, "stopped");
		Thread.sleep(300);

		assertThat(states(view(run))).containsExactly("b:unknown", "a:pending");
		assertThat(SEEN).containsExactly("DELETE /things/two");

		decide(run, view(run).get("items").get(0).get("id").asLong(), "done");
		awaitUndo(run, "done");

		assertThat(SEEN).containsExactly("DELETE /things/two", "DELETE /things/one");
		assertThat(view(run).get("record").toString()).contains("marked as done");
	}

	/** The process stopped between sending and saving the answer. */
	@Test
	void aRequestThatWasBeingSentWhenTheAppStoppedIsNotSentAgain() throws Exception {
		var run = run("succeeded", create("a", "one"), create("b", "two"));
		SEEN.clear();
		ANSWERS.put("DELETE /things/two", 500);
		confirm(run);
		awaitUndo(run, "stopped");
		SEEN.clear();
		ANSWERS.clear();
		jdbc.sql("update undo_action set status = 'sending' where node_id = 'b'").update();
		jdbc.sql("update undo set status = 'running'").update();

		assertThat(undoer.work(run)).isEqualTo("stopped");

		assertThat(SEEN).isEmpty();
		assertThat(states(view(run))).containsExactly("b:unknown", "a:pending");
	}

	@Test
	void secretsAreSentButNeverKeptOrShown() throws Exception {
		var run = run("succeeded", new Node("a", "http", Map.of("url", base + "/things",
				"body", Map.of("name", "one"),
				"undo", Map.of("method", "POST", "url", base + "/undo/{{output.body.id}}",
						"headers", Map.of("Authorization", "Bearer {{secret.API}}"),
						"body", Map.of("key", "{{secret.API}}")))));
		ANSWERS.put("POST /undo/one", 400);

		var preview = view(run);
		confirm(run);
		awaitUndo(run, "stopped");

		assertThat(preview.toString()).doesNotContain(SECRET);
		assertThat(view(run).toString()).doesNotContain(SECRET).contains("[secret]");
		for (var table : List.of("run_step", "run", "undo", "undo_action", "undo_record")) {
			assertThat(jdbc.sql("select coalesce(string_agg(t::text, ' '), '') from " + table + " t")
					.query(String.class).single()).as(table).doesNotContain(SECRET);
		}
	}

	@Test
	void onlyARunThatIsOverCanBeUndoneAndAnUndoneRunIsNotTriedAgain() throws Exception {
		var waiting = run("waiting", create("a", "one"),
				new Node("pause", "delay", Map.of("for", "1h")));
		assertThat(view(waiting).get("available").asBoolean()).isFalse();
		assertThat(perform(post("/api/runs/" + waiting + "/undo")).getStatus()).isEqualTo(409);

		jdbc.sql("delete from workflow").update();
		ANSWERS.put("GET /broken", 500);
		var parked = run("parked", create("b", "two"), new Node("broken", "http", Map.of("url", base + "/broken")));
		SEEN.clear();
		ANSWERS.clear();
		assertThat(view(parked).get("available").asBoolean()).isTrue();
		confirm(parked);
		awaitUndo(parked, "done");

		perform(post("/api/runs/" + parked + "/replay"));

		assertThat(status(parked)).isEqualTo("parked");
		assertThat(SEEN).containsExactly("DELETE /things/two");
	}

	@Test
	void aRequestThatFailedMayStillHaveActedAndCannotBeUndone() throws Exception {
		ANSWERS.put("POST /broken", 500);
		var run = run("parked", create("a", "one"), new Node("broken", "http",
				Map.of("url", base + "/broken", "method", "POST",
						"undo", Map.of("method", "DELETE", "url", base + "/broken"))));

		var items = view(run).get("items");

		assertThat(items.get(0).get("state").asString()).isEqualTo("cant");
		assertThat(items.get(0).get("note").asString()).contains("unknown");
	}

	@Test
	void aMissingOrEmptyValueNeverBecomesAShorterAddress() throws Exception {
		var run = run("succeeded", new Node("a", "http", Map.of("url", base + "/things", "body", "one",
				"undo", Map.of("method", "DELETE", "url", base + "/things/{{output.body.nothing}}"))),
				new Node("b", "http", Map.of("url", base + "/things", "body", "two",
						"undo", Map.of("method", "DELETE", "url", base + "/things/{{output.body.empty}}"))));

		assertThat(states(view(run))).containsExactly("b:cant", "a:cant");
	}

	@Test
	void editingTheWorkflowDoesNotChangeHowAnOldRunIsUndone() throws Exception {
		var run = run("succeeded", create("a", "one"));
		var workflow = workflows.get(jdbc.sql("select id from workflow").query(Long.class).single());
		var changed = new Node("a", "http", Map.of("url", base + "/things",
				"undo", Map.of("method", "DELETE", "url", base + "/something-else")));
		workflows.update(workflow.id(), workflow.version(), new WorkflowDraft(workflow.name(), "generic",
				"PAY_WEBHOOK_SECRET", List.of(changed), List.of()));
		SEEN.clear();

		confirm(run);
		awaitUndo(run, "done");

		assertThat(SEEN).containsExactly("DELETE /things/one");
	}

	@Test
	void aConnectionMadeAgainUnderTheSameNameIsNotTrusted() throws Exception {
		connect();
		var run = run("succeeded", new Node("a", "http", Map.of("url", base + "/things", "body", "one",
				"undo", Map.of("method", "DELETE", "url", base + "/things/1", "connection", "books"))));
		assertThat(states(view(run))).containsExactly("a:pending");

		var id = jdbc.sql("select id from connection").query(Long.class).single();
		perform(delete("/api/connections/" + id));
		connect();

		var item = view(run).get("items").get(0);
		assertThat(item.get("state").asString()).isEqualTo("cant");
		assertThat(item.get("note").asString()).contains("books");
	}

	@Test
	void undoNeedsTheOwnerAndTheCsrfToken() throws Exception {
		var run = run("succeeded", create("a", "one"));
		SEEN.clear();

		assertThat(mvc.perform(get("/api/runs/" + run + "/undo")).andReturn().getResponse().getStatus())
				.isEqualTo(401);
		assertThat(mvc.perform(post("/api/runs/" + run + "/undo").with(user("owner"))).andReturn().getResponse()
				.getStatus()).isEqualTo(403);
		assertThat(mvc.perform(post("/api/runs/" + run + "/undo").with(csrf())).andReturn().getResponse()
				.getStatus()).isEqualTo(401);
		assertThat(SEEN).isEmpty();
	}

	@Test
	void anUnfinishedUndoKeepsItsRunAndAFinishedOneIsCountedFromThen() throws Exception {
		var stopped = run("succeeded", create("a", "one"));
		ANSWERS.put("DELETE /things/one", 409);
		confirm(stopped);
		awaitUndo(stopped, "stopped");
		ANSWERS.clear();
		jdbc.sql("delete from workflow").update();
		var recent = run("succeeded", create("b", "two"));
		confirm(recent);
		awaitUndo(recent, "done");
		jdbc.sql("update run set finished_at = now() - interval '40 days'").update();
		jdbc.sql("update webhook_event set received_at = now() - interval '40 days'").update();

		OldEventsAccess.delete(context);

		assertThat(count("run")).isEqualTo(2);
		jdbc.sql("update undo set finished_at = now() - interval '40 days' where status = 'done'").update();
		OldEventsAccess.delete(context);
		assertThat(jdbc.sql("select id from run").query(Long.class).list()).containsExactly(stopped);
	}

	@Test
	void theValidatorChecksTheUndoRequestLikeTheRequest() {
		assertThat(problems(Map.of("url", base, "undo", Map.of("url", base)))).contains("undo", "method");
		assertThat(problems(Map.of("url", base, "undo", Map.of("method", "DELETE", "url", "{{trigger.body.u}}"))))
				.contains("undo", "host");
		assertThat(problems(Map.of("url", base, "undo", Map.of("method", "DELETE", "url", base, "other", 1))))
				.contains("unknown setting other");
		assertThat(problems(Map.of("url", base + "/{{output.body.id}}"))).contains("output");
		assertThat(problems(Map.of("url", base, "undo",
				Map.of("method", "DELETE", "url", base + "/{{output.body.id}}", "body", "{{steps.nope.x}}"))))
				.contains("steps.nope");
		assertThat(problems(Map.of("url", base, "undo",
				Map.of("method", "DELETE", "url", base + "/{{output.body.id}}")))).isEmpty();
	}

	private String problems(Map<String, Object> config) {
		return validator.check(new WorkflowDraft("x", "generic", "PAY_WEBHOOK_SECRET",
				List.of(new Node("a", "http", config)), List.of())).stream()
				.map(Validator.Problem::message).reduce("", (a, b) -> a + " " + b);
	}

	/** An http step that creates a thing called {@code name}, and can delete it. */
	private static Node create(String id, String name) {
		return new Node(id, "http", Map.of("url", base + "/things", "body", Map.of("name", name),
				"undo", Map.of("method", "DELETE", "url", base + "/things/{{output.body.id}}")));
	}

	/** Saves the steps one after another and runs them until the run is in that state. */
	private long run(String status, Node... nodes) {
		var edges = new ArrayList<Edge>();
		for (int i = 1; i < nodes.length; i++) {
			edges.add(new Edge(nodes[i - 1].id(), nodes[i].id()));
		}
		var draft = new WorkflowDraft("w" + UUID.randomUUID(), "generic", "PAY_WEBHOOK_SECRET", List.of(nodes), edges);
		return finish(workflows.create(draft), "{}", status);
	}

	private long finish(Workflow workflow, String body, String status) {
		var run = intake.accept(workflow, UUID.randomUUID().toString(), body.getBytes()).orElseThrow();
		await(() -> status(run).equals(status));
		return run;
	}

	private void connect() throws Exception {
		var request = new LinkedHashMap<String, Object>();
		request.put("app", "generic");
		request.put("name", "books");
		request.put("key", "k-123456789");
		request.put("hosts", List.of(base));
		request.put("header", "Authorization");
		request.put("prefix", "Bearer ");
		var response = perform(post("/api/connections").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(request)));
		assertThat(response.getStatus()).as(response.getContentAsString()).isLessThan(300);
	}

	private String status(long run) {
		return jdbc.sql("select status from run where id = ?").param(run).query(String.class).single();
	}

	private org.springframework.mock.web.MockHttpServletResponse perform(MockHttpServletRequestBuilder request)
			throws Exception {
		return mvc.perform(request.with(user("owner")).with(csrf())).andReturn().getResponse();
	}

	private JsonNode view(long run) {
		try {
			return json.readTree(perform(get("/api/runs/" + run + "/undo")).getContentAsString());
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private void confirm(long run) throws Exception {
		assertThat(perform(post("/api/runs/" + run + "/undo")).getStatus()).isEqualTo(200);
	}

	private void decide(long run, long action, String decision) throws Exception {
		assertThat(perform(post("/api/runs/" + run + "/undo/actions/" + action)
				.contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"" + decision + "\"}")).getStatus())
				.isEqualTo(200);
	}

	private void awaitUndo(long run, String status) {
		await(() -> view(run).get("status").asString("").equals(status));
	}

	private static List<String> states(JsonNode view) {
		var states = new ArrayList<String>();
		view.get("items").forEach(item -> states.add(item.get("node").asString() + ":" + item.get("state").asString()));
		return states;
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
