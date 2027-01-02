package com.example.flowstate.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

import com.example.flowstate.WebhookTest;
import com.example.flowstate.Workflows;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Workflow;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;

/** With the worker running: three attempts, no real waiting. */
@WebhookTest
@Import(TestSteps.class)
@TestPropertySource(properties = { "flowstate.retry-delays=10ms,10ms", "db-scheduler.polling-interval=50ms" })
class EngineTest {

	@LocalServerPort
	int port;

	@Autowired
	EventIntake intake;

	@Autowired
	RunStore runs;

	@Autowired
	Replay replay;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	SchedulerClient scheduler;

	@BeforeEach
	void reset() {
		await(() -> count("scheduled_tasks") == 0);
		jdbc.sql("delete from webhook_event").update();
		TestSteps.RAN.clear();
		TestSteps.FAILURES_LEFT.set(0);
	}

	@Test
	void aSignedRequestBecomesAFinishedRun() throws Exception {
		assertThat(sendToFirst("evt_1", "{}")).isEqualTo(202);

		var run = awaitStatus("succeeded");

		assertThat(run.workflow()).isEqualTo("first");
		assertThat(run.finishedAt()).isNotNull();
		assertThat(runs.steps(run.id())).singleElement().satisfies(step -> {
			assertThat(step.nodeId()).isEqualTo("step1");
			assertThat(step.type()).isEqualTo("log");
			assertThat(step.status()).isEqualTo("succeeded");
			assertThat(step.attempts()).isOne();
			assertThat(step.output()).contains("message");
		});
		await(() -> count("scheduled_tasks") == 0);
	}

	@Test
	void aRetryResumesAtTheFailedStep() {
		TestSteps.FAILURES_LEFT.set(2);

		accept("record", "flaky", "record");

		var run = awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("step1", "step2", "step2", "step2", "step3");
		assertThat(runs.steps(run.id())).extracting(RunStore.StepRun::attempts).containsExactly(1, 3, 1);
		assertThat(runs.steps(run.id())).extracting(RunStore.StepRun::error).containsOnlyNulls();
	}

	@Test
	void afterTheLastAttemptTheRunIsParkedAndCanBeReplayed() {
		TestSteps.FAILURES_LEFT.set(3);
		accept("record", "flaky");

		var parked = awaitStatus("parked");
		await(() -> count("scheduled_tasks") == 0);
		assertThat(runs.steps(parked.id())).last().satisfies(step -> {
			assertThat(step.status()).isEqualTo("failed");
			assertThat(step.attempts()).isEqualTo(3);
			assertThat(step.error()).contains("flaky failed");
		});

		assertThat(replay.replay(parked.id())).isTrue();

		awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("step1", "step2", "step2", "step2", "step2");
	}

	@Test
	void onlyAParkedRunCanBeReplayed() {
		accept("record");
		var run = awaitStatus("succeeded");

		assertThat(replay.replay(run.id())).isFalse();
		assertThat(replay.replay(-1)).isFalse();
		assertThat(count("scheduled_tasks")).isZero();
	}

	@Test
	void aStepTypeThatNoLongerExistsParksTheRun() {
		accept("gone");

		var run = awaitStatus("parked");

		assertThat(runs.steps(run.id())).singleElement()
				.satisfies(step -> assertThat(step.error()).contains("gone"));
	}

	@Test
	void aRunKeepsTheGraphItStartedWith() {
		accept("record", "record");

		var run = awaitStatus("succeeded");

		assertThat(run.graph()).isEqualTo(Graph.line(List.of(new Workflow.Step("record"), new Workflow.Step("record"))));
	}

	@Test
	void dataFlowsFromTheTriggerAndBetweenSteps() {
		acceptSteps("{\"email\":\"a@b.com\"}",
				new Workflow.Step("first", "set", Map.of("who", "{{trigger.body.email}}")),
				new Workflow.Step("second", "set", Map.of("loud", "{{upper(steps.first.who)}}")));

		var run = awaitStatus("succeeded");

		assertThat(runs.steps(run.id())).last().extracting(RunStore.StepRun::output).asString().contains("A@B.COM");
	}

	@Test
	void aBodyThatIsNotJsonIsText() {
		acceptSteps("plain words", new Workflow.Step(null, "set", Map.of("got", "{{trigger.body}}")));

		var run = awaitStatus("succeeded");

		assertThat(runs.steps(run.id())).singleElement().extracting(RunStore.StepRun::output).asString()
				.contains("plain words");
	}

	@Test
	void aFilterThatDoesNotPassEndsTheRunWithoutTheRest() {
		acceptSteps("", new Workflow.Step(null, "filter", Map.of("when", "{{false}}")), new Workflow.Step("record"));

		var run = awaitStatus("succeeded");

		assertThat(runs.steps(run.id())).singleElement();
		assertThat(TestSteps.RAN).isEmpty();
	}

	@Test
	void aDelayHoldsTheRunAndThenGoesOn() {
		acceptSteps("", new Workflow.Step(null, "delay", Map.of("for", "1s")), new Workflow.Step("record"));

		var waiting = awaitStatus("waiting");
		assertThat(TestSteps.RAN).isEmpty();

		var run = awaitStatus("succeeded");
		assertThat(TestSteps.RAN).containsExactly("step2");
		assertThat(Duration.between(waiting.createdAt(), run.finishedAt())).isGreaterThan(Duration.ofMillis(900));
		assertThat(runs.steps(run.id())).first().extracting(RunStore.StepRun::attempts).isEqualTo(1);
	}

	/** Runs from before steps had settings are stored without them. */
	@Test
	void anOldStoredGraphStillLoads() {
		accept("record");
		var run = awaitStatus("succeeded");
		jdbc.sql("""
				update run set graph = '{"nodes":[{"id":"step1","type":"log"}],"edges":[]}' where id = ?""")
				.param(run.id()).update();

		assertThat(runs.find(run.id()).orElseThrow().graph().nodes()).containsExactly(new Graph.Node("step1", "log"));
	}

	/** A step that takes the process down leaves no error behind, only a counted attempt. */
	@Test
	void aStepThatKeepsKillingTheWorkerIsNotRunForever() {
		TestSteps.FAILURES_LEFT.set(3);
		accept("flaky");
		var run = awaitStatus("parked");
		await(() -> count("scheduled_tasks") == 0);
		TestSteps.RAN.clear();
		jdbc.sql("update run set status = 'running' where id = ?").param(run.id()).update();
		var eventId = jdbc.sql("select event_id from run where id = ?").param(run.id()).query(Long.class).single();

		queue(eventId);

		awaitStatus("parked");
		assertThat(TestSteps.RAN).isEmpty();
	}

	/** Events accepted before there was a worker have a job but no run. */
	@Test
	void anEventWithoutARunGetsOne() {
		var eventId = jdbc.sql("""
				insert into webhook_event (workflow, event_id, body, owner_id) values ('first', 'evt_old', ''::bytea, (select id from app_user where owner))
				returning id""").query(Long.class).single();

		queue(eventId);

		assertThat(awaitStatus("succeeded").workflow()).isEqualTo("first");
	}

	private void queue(long eventId) {
		scheduler.scheduleIfNotExists(TaskDescriptor.of("run-workflow").instance(Long.toString(eventId)).build(),
				Instant.now());
	}

	private void accept(String... types) {
		acceptSteps("", Arrays.stream(types).map(Workflow.Step::new).toArray(Workflow.Step[]::new));
	}

	private void acceptSteps(String body, Workflow.Step... steps) {
		intake.accept(Workflows.line(1000, "made-up", steps), "evt_1",
				body.getBytes(StandardCharsets.UTF_8));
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

	private int sendToFirst(String id, String text) throws Exception {
		var body = text.getBytes(StandardCharsets.UTF_8);
		var timestamp = Instant.now().getEpochSecond();
		var request = HttpRequest
				.newBuilder(URI.create("http://127.0.0.1:" + port + "/hooks/test-hook-0000000000000000000000000000000000000001"))
				.header("webhook-id", id)
				.header("webhook-timestamp", Long.toString(timestamp))
				.header("webhook-signature", sign(id, timestamp, body))
				.POST(HttpRequest.BodyPublishers.ofByteArray(body))
				.build();
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
		}
	}

	private static String sign(String id, long timestamp, byte[] body) throws GeneralSecurityException {
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("test-only-secret-number-one!!".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
		return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(body));
	}
}
