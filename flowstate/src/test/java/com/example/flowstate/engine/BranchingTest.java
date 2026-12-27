package com.example.flowstate.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

import com.example.flowstate.WebhookTest;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowService;

@WebhookTest
@Import(TestSteps.class)
@TestPropertySource(properties = { "flowstate.retry-delays=10ms,10ms", "db-scheduler.polling-interval=50ms" })
class BranchingTest {

	@Autowired
	EventIntake intake;

	@Autowired
	RunStore runs;

	@Autowired
	Replay replay;

	@Autowired
	WorkflowService workflows;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void reset() {
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from workflow where name like 'm7-%'").update();
		TestSteps.RAN.clear();
		TestSteps.FAILURES_LEFT.set(0);
	}

	@Test
	void ifTakesOneSideAndMergeRunsAfterwards() {
		accept("{\"paid\":false}", List.of(
				new Node("check", "if", Map.of("when", "{{trigger.body.paid}}")),
				new Node("yes", "record"), new Node("no", "record"), new Node("join", "merge")),
				List.of(new Edge("check", "yes", "true"), new Edge("check", "no", "false"),
						new Edge("yes", "join"), new Edge("no", "join")));

		var run = awaitStatus("succeeded");

		assertThat(TestSteps.RAN).containsExactly("no");
		assertThat(output(run, "join")).contains("\"no\"").doesNotContain("\"yes\"");
	}

	@Test
	void switchTakesTheMatchingCaseOrTheDefault() {
		var nodes = List.of(new Node("route", "switch",
				Map.of("value", "{{trigger.body.level}}", "cases", List.of("high", "low"))),
				new Node("h", "record"), new Node("l", "record"), new Node("other", "record"));
		var edges = List.of(new Edge("route", "h", "high"), new Edge("route", "l", "low"),
				new Edge("route", "other", "default"));

		accept("{\"level\":\"low\"}", nodes, edges);
		awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("l");

		TestSteps.RAN.clear();
		jdbc.sql("delete from webhook_event").update();
		accept("{\"level\":\"odd\"}", nodes, edges);
		awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("other");
	}

	@Test
	void aLoopRunsItsStepsForEachItemThenGoesOn() {
		accept("{\"names\":[\"ada\",\"bo\"]}", List.of(
				new Node("each", "loop", Map.of("over", "{{trigger.body.names}}")),
				new Node("shout", "set", Map.of("name", "{{upper(loop.item)}}", "at", "{{loop.index}}")),
				new Node("after", "set", Map.of("first", "{{steps.each.results[0].shout.name}}", "n",
						"{{steps.each.count}}"))),
				List.of(new Edge("each", "shout", "each"), new Edge("each", "after")));

		var run = awaitStatus("succeeded");

		assertThat(runs.steps(run.id())).filteredOn(s -> s.nodeId().equals("shout"))
				.extracting(RunStore.StepRun::item).containsExactly(0, 1);
		assertThat(output(run, "after")).contains("ADA").contains("2");
	}

	@Test
	void aLoopRetriesOnlyTheItemThatFailed() {
		TestSteps.FAILURES_LEFT.set(1);
		accept("[1,2]", List.of(new Node("each", "loop", Map.of("over", "{{trigger.body}}")),
				new Node("before", "record"), new Node("shaky", "flaky")),
				List.of(new Edge("each", "before", "each"), new Edge("before", "shaky")));

		awaitStatus("succeeded");

		assertThat(TestSteps.RAN).containsExactly("before", "shaky", "shaky", "before", "shaky");
	}

	@Test
	void aListOverTheLimitFailsRatherThanBeingCut() {
		accept("[1,2,3]", List.of(new Node("each", "loop", Map.of("over", "{{trigger.body}}", "limit", 2)),
				new Node("body", "record")), List.of(new Edge("each", "body", "each")));

		var run = awaitStatus("parked");

		assertThat(TestSteps.RAN).isEmpty();
		assertThat(runs.steps(run.id())).singleElement()
				.satisfies(s -> assertThat(s.error()).contains("3 items").contains("2"));
	}

	@Test
	void anErrorPathIsTakenAfterTheLastAttempt() {
		TestSteps.FAILURES_LEFT.set(99);
		accept("", List.of(new Node("call", "flaky"), new Node("normal", "record"),
				new Node("rescue", "set", Map.of("why", "{{steps.call.error}}"))),
				List.of(new Edge("call", "normal"), new Edge("call", "rescue", "error")));

		var run = awaitStatus("succeeded");

		assertThat(TestSteps.RAN).containsExactly("call", "call", "call");
		assertThat(output(run, "rescue")).contains("flaky failed");
		assertThat(runs.steps(run.id())).first().extracting(RunStore.StepRun::status).isEqualTo("failed");
	}

	@Test
	void aBrokenBranchDoesNotHoldUpTheOtherAndReplayFinishesIt() {
		TestSteps.FAILURES_LEFT.set(3);
		accept("", List.of(new Node("start", "record"), new Node("broken", "flaky"), new Node("fine", "record")),
				List.of(new Edge("start", "broken"), new Edge("start", "fine")));

		var run = awaitStatus("parked");
		assertThat(TestSteps.RAN).contains("fine");

		TestSteps.RAN.clear();
		assertThat(replay.replay(run.id())).isTrue();
		awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("broken");
	}

	@Test
	void aParkedRunStartsTheFailureWorkflowOnce() {
		var handler = workflows.create(draft("m7-handler", null,
				List.of(new Node("note", "set", Map.of("who", "{{trigger.body.workflow}}"))), List.of()));
		workflows.setEnabled(handler.id(), true);
		var broken = workflows.create(draft("m7-broken", handler.id(), List.of(new Node("call", "flaky")), List.of()));
		TestSteps.FAILURES_LEFT.set(99);

		intake.accept(workflows.setEnabled(broken.id(), true), "evt_1", new byte[0]);

		await(() -> runs.latestOf(handler.id(), 5).stream().anyMatch(r -> r.status().equals("succeeded")));
		assertThat(runs.latestOf(handler.id(), 5)).singleElement()
				.satisfies(r -> assertThat(output(r, "note")).contains("m7-broken"));
	}

	@Test
	void aFailureWorkflowThatFailsDoesNotStartAnother() {
		var first = workflows.create(draft("m7-a", null, List.of(new Node("call", "flaky")), List.of()));
		var second = workflows.create(draft("m7-b", first.id(), List.of(new Node("call", "flaky")), List.of()));
		workflows.update(first.id(), 1, draft("m7-a", second.id(), List.of(new Node("call", "flaky")), List.of()));
		workflows.setEnabled(first.id(), true);
		TestSteps.FAILURES_LEFT.set(999);

		intake.accept(workflows.setEnabled(second.id(), true), "evt_1", new byte[0]);

		await(() -> runs.latest(10).size() == 2 && runs.latest(10).stream().allMatch(r -> r.status().equals("parked")));
		await(() -> count("scheduled_tasks") == 0);
		assertThat(runs.latest(10)).hasSize(2);
	}

	private static WorkflowDraft draft(String name, Long onFailure, List<Node> nodes, List<Edge> edges) {
		return new WorkflowDraft(name, "generic", "TEST_SECRET_FIRST", nodes, edges, onFailure);
	}

	private void accept(String body, List<Node> nodes, List<Edge> edges) {
		intake.accept(new Workflow(1000, "made-up", "unused", "generic", "unused", true, 1, new Graph(nodes, edges)),
				"evt_1", body.getBytes(StandardCharsets.UTF_8));
	}

	private String output(RunStore.Run run, String node) {
		return runs.steps(run.id()).stream().filter(s -> s.nodeId().equals(node)).findFirst().orElseThrow().output();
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
