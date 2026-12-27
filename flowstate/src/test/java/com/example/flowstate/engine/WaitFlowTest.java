package com.example.flowstate.engine;

import static com.example.flowstate.waiting.WaitTests.address;
import static com.example.flowstate.waiting.WaitTests.await;
import static com.example.flowstate.waiting.WaitTests.invoice;
import static com.example.flowstate.waiting.WaitTests.payment;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.waiting.WaitTests;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph.Node;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowService;

@IntegrationTest
@Import(TestSteps.class)
@TestPropertySource(properties = { "flowstate.retry-delays=10ms,10ms", "db-scheduler.polling-interval=50ms",
		"PAY_WEBHOOK_SECRET=" + WaitFlowTest.SECRET })
class WaitFlowTest {

	static final String SECRET = "whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=";

	@LocalServerPort
	int port;

	@Autowired
	EventIntake intake;

	@Autowired
	RunStore runs;

	@Autowired
	WorkflowService workflows;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void reset() {
		jdbc.sql("delete from scheduled_tasks where not picked").update();
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from wait_event").update();
		jdbc.sql("delete from workflow").update();
		TestSteps.RAN.clear();
		TestSteps.FAILURES_LEFT.set(0);
	}

	@Test
	void aMatchingEventTakesTheReceivedExitAndItsDataCanBeRead() {
		var draft = invoice("wait-match", "1h");
		var nodes = new java.util.ArrayList<>(draft.nodes());
		nodes.set(1, new Node("thanks", "set", Map.of("paid", "{{steps.payment.body.data.amount}}")));
		var workflow = workflows.create(new WorkflowDraft(draft.name(), draft.connector(), draft.secretEnv(), nodes,
				draft.edges()));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");
		assertThat(output(run, "payment")).contains("A-1", "data.order_id", "until");

		assertThat(send(workflow, payment("A-1"))).isEqualTo(202);

		awaitStatus(run, "succeeded");
		assertThat(output(run, "thanks")).contains("250");
		assertThat(TestSteps.RAN).isEmpty();
	}

	@Test
	void anotherOrdersEventChangesNothingAndTheDeadlineTakesTheTimeoutExit() {
		var workflow = workflows.create(invoice("wait-timeout", "2s"));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");

		send(workflow, payment("B-2"));
		send(workflow, "{\"data\":{}}");
		send(workflow, "not json");

		awaitStatus(run, "succeeded");
		assertThat(TestSteps.RAN).containsExactly("remind");
		assertThat(output(run, "payment")).contains("\"received\": false").doesNotContain("body");
	}

	@Test
	void anEventThatArrivesBeforeTheRunWaitsIsNotLost() {
		var workflow = workflows.create(invoice("wait-early", "1h",
				new Node("pause", "delay", Map.of("for", "2s"))));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");

		send(workflow, payment("A-1"));

		awaitStatus(run, "succeeded");
		assertThat(TestSteps.RAN).containsExactly("thanks");
	}

	@Test
	void anEventFromBeforeTheRunBeganDoesNotCount() {
		var workflow = workflows.create(invoice("wait-old", "2s"));
		send(workflow, payment("A-1"));
		var run = start(workflow, "A-1");

		awaitStatus(run, "succeeded");

		assertThat(TestSteps.RAN).containsExactly("remind");
	}

	@Test
	void theSameEventSentTwiceResumesOnce() {
		var workflow = workflows.create(invoice("wait-twice", "1h"));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");

		for (int i = 0; i < 2; i++) {
			assertThat(WaitTests.send(port, address(workflow.graph()), "same-id", payment("A-1"), SECRET, Instant.now()))
					.isEqualTo(202);
		}

		awaitStatus(run, "succeeded");
		assertThat(TestSteps.RAN).containsExactly("thanks");
		assertThat(count("wait_event")).isOne();
	}

	@Test
	void everyRunThatMatchesGoesOn() {
		var workflow = workflows.create(invoice("wait-many", "1h"));
		var first = start(workflow, "42");
		var second = start(workflow, "42");
		var other = start(workflow, "43");
		awaitStatus(first, "waiting");
		awaitStatus(second, "waiting");
		awaitStatus(other, "waiting");

		// a number in the event matches the text the run holds
		send(workflow, payment(42));

		awaitStatus(first, "succeeded");
		awaitStatus(second, "succeeded");
		assertThat(status(other)).isEqualTo("waiting");
	}

	@Test
	void anEventAfterTheDeadlineTakesTheTimeoutExitOnly() {
		var workflow = workflows.create(invoice("wait-late", "1h"));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");
		jdbc.sql("update run_wait set deadline = now() - interval '1 second'").update();

		send(workflow, payment("A-1"));
		wake();

		awaitStatus(run, "succeeded");
		assertThat(TestSteps.RAN).containsExactly("remind");
	}

	@Test
	void eventsForAnAddressAreAcceptedWhileTheWorkflowIsOffAndWhileRunsStillWaitForADeletedOne() {
		var workflow = workflows.create(invoice("wait-deleted", "1h"));
		assertThat(send(workflow, payment("x"))).isEqualTo(202);
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");

		workflows.delete(workflow.id());

		assertThat(send(workflow, payment("A-1"))).isEqualTo(202);
		awaitStatus(run, "succeeded");
		assertThat(send(workflow, payment("A-1"))).isEqualTo(404);
	}

	@Test
	void aBadSignatureAStaleTimeAndAHugeBodyAreRefused() {
		var workflow = workflows.create(invoice("wait-bad", "1h"));
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");
		var address = address(workflow.graph());
		var other = "whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItdHdvISE=";

		assertThat(WaitTests.send(port, address, "a", payment("A-1"), other, Instant.now())).isEqualTo(401);
		assertThat(WaitTests.send(port, address, "b", payment("A-1"), SECRET, Instant.now().minusSeconds(3600)))
				.isEqualTo(401);
		assertThat(WaitTests.send(port, address, "c", "x".repeat(1024 * 1024 + 1), SECRET, Instant.now()))
				.isEqualTo(413);
		assertThat(WaitTests.send(port, "0".repeat(64), "d", "{}", SECRET, Instant.now())).isEqualTo(404);

		assertThat(count("wait_event")).isZero();
		assertThat(status(run)).isEqualTo("waiting");
	}

	@Test
	void aTestRunWaitsAtMostFiveMinutes() {
		var workflow = workflows.create(invoice("wait-testrun", "3d"));
		var run = intake.accept(workflow, "test-run." + UUID.randomUUID(), "{\"order_id\":\"A\"}".getBytes())
				.orElseThrow();

		awaitStatus(run, "waiting");

		var deadline = jdbc.sql("select deadline from run_wait").query(java.time.OffsetDateTime.class).single();
		assertThat(deadline.toInstant()).isBefore(Instant.now().plus(Duration.ofMinutes(6)));
	}

	@Test
	void aRunWithoutTheValueToWaitForFailsInsteadOfMatchingAnything() {
		var workflow = workflows.create(invoice("wait-empty", "1h"));
		var run = intake.accept(workflow, "empty", "{}".getBytes()).orElseThrow();

		awaitStatus(run, "parked");

		assertThat(count("run_wait")).isZero();
	}

	/** A scheduled or manual workflow names no connector, and can wait all the same. */
	@Test
	void aWorkflowThatIsNotStartedByAWebhookCanWaitToo() {
		var draft = invoice("wait-manual", "1h");
		var workflow = workflows.create(new WorkflowDraft(draft.name(), null, null, draft.nodes(), draft.edges(), null,
				new com.example.flowstate.workflow.Trigger("manual", null, null)));
		workflows.setEnabled(workflow.id(), true);
		var run = start(workflow, "A-1");
		awaitStatus(run, "waiting");

		assertThat(send(workflow, payment("A-1"))).isEqualTo(202);

		awaitStatus(run, "succeeded");
	}

	private long start(Workflow workflow, String order) {
		return intake.accept(workflow, UUID.randomUUID().toString(), ("{\"order_id\":\"" + order + "\"}").getBytes())
				.orElseThrow();
	}

	private int send(Workflow workflow, String body) {
		return WaitTests.send(port, address(workflow.graph()), body);
	}

	private void wake() {
		await(() -> jdbc.sql("update scheduled_tasks set execution_time = now() where not picked").update() > 0
				|| count("scheduled_tasks") == 0);
	}

	private String status(long run) {
		return runs.find(run).orElseThrow().status();
	}

	private void awaitStatus(long run, String status) {
		await(() -> status(run).equals(status));
	}

	private String output(long run, String node) {
		return runs.steps(run).stream().filter(step -> step.nodeId().equals(node)).findFirst().orElseThrow().output();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
