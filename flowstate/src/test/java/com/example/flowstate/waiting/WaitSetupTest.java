package com.example.flowstate.waiting;

import static com.example.flowstate.waiting.WaitTests.address;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.engine.Await;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;
import com.example.flowstate.workflow.Validator;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowService;

import tools.jackson.databind.json.JsonMapper;

/** Saving a workflow with a wait in it, and trying the wait in the editor. */
@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "PAY_WEBHOOK_SECRET=" + WaitTests.SECRET })
class WaitSetupTest {

	@LocalServerPort
	int port;

	@Autowired
	WorkflowService workflows;

	@Autowired
	Validator validator;

	@Autowired
	Waits waits;

	@Autowired
	EventIntake intake;

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void empty() {
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from wait_event").update();
	}

	@Test
	void eachWaitGetsAnAddressThatStaysAndIsNotShared() {
		var created = workflows.create(WaitTests.invoice("one", "1h"));
		var address = address(created.graph());
		assertThat(address).matches("[0-9a-f]{64}");

		// kept when sent back, and when left out, as a hand-written file would
		var again = workflows.update(created.id(), 1, WorkflowDraft.of(created));
		assertThat(address(again.graph())).isEqualTo(address);
		var without = workflows.update(created.id(), 2, WaitTests.invoice("one", "1h"));
		assertThat(address(without.graph())).isEqualTo(address);

		// a copy gets its own
		var copy = WorkflowDraft.of(without);
		var other = workflows.create(new WorkflowDraft("two", copy.connector(), copy.secretEnv(), copy.nodes(),
				copy.edges()));
		assertThat(address(other.graph())).matches("[0-9a-f]{64}").isNotEqualTo(address);
	}

	@Test
	void theValidatorSaysWhatIsWrongWithAWait() {
		assertThat(problems(new Node("w", "wait", Map.of()))).contains("secret-env");
		assertThat(problems(wait("NOT_SET_WEBHOOK_SECRET", "id", "x", "1h"))).contains("is not set");
		assertThat(problems(wait("PAY_WEBHOOK_SECRET", "id", "x", "31d"))).contains("30 days");
		assertThat(problems(wait("PAY_WEBHOOK_SECRET", "a..b", "x", "1h"))).contains("match");

		var looped = new WorkflowDraft("x", "generic", "PAY_WEBHOOK_SECRET",
				List.of(new Node("each", "loop", Map.of("over", "{{trigger.body.items}}")),
						wait("PAY_WEBHOOK_SECRET", "id", "x", "1h")),
				List.of(new Edge("each", "w", "each")));
		assertThat(validator.check(looped)).extracting(Validator.Problem::message).anyMatch(m -> m.contains("loop"));

		var plain = new WorkflowDraft("x", "generic", "PAY_WEBHOOK_SECRET",
				List.of(wait("PAY_WEBHOOK_SECRET", "id", "x", "1h"), new Node("next", "log")),
				List.of(new Edge("w", "next")));
		assertThat(validator.check(plain)).extracting(Validator.Problem::message)
				.anyMatch(m -> m.contains("named exit"));
	}

	@Test
	void testingAWaitDoesNotWaitButSaysWhetherASampleWouldMatch() throws Exception {
		var workflow = workflows.create(WaitTests.invoice("try", "1h"));

		assertThat(testStep(workflow, null)).contains("\"value\":\"A-1\"", "\"found\":false");
		assertThat(testStep(workflow, WaitTests.payment("A-1"))).contains("\"matches\":true", "\"amount\":250");
		assertThat(testStep(workflow, WaitTests.payment("B-9"))).contains("\"matches\":false");

		// without a typed sample, the last event that reached the address is used
		WaitTests.send(port, address(workflow.graph()), WaitTests.payment("A-1"));
		assertThat(testStep(workflow, null)).contains("\"found\":true", "\"matches\":true");
	}

	/** It arrived in time, so it counts, however late the worker gets to it. */
	@Test
	void anEventBeforeTheDeadlineWinsEvenIfItIsLookedAtAfterwards() {
		var workflow = workflows.create(WaitTests.invoice("late-look", "1h"));
		var address = address(workflow.graph());
		var run = intake.accept(workflow, "one", "{}".getBytes()).orElseThrow();
		waits.register(run, "payment", new Await(address, "PAY_WEBHOOK_SECRET", "id", "7", Duration.ofHours(1)));
		assertThat(waits.resolve(run, "payment")).isEmpty();

		waits.receive(address, "evt", "{\"id\":7}".getBytes());
		jdbc.sql("update run_wait set deadline = now() - interval '1 second'").update();

		assertThat(waits.resolve(run, "payment")).get().extracting(Waits.Resolution::port).isEqualTo("received");
		// and it stays so
		assertThat(waits.resolve(run, "payment")).get().extracting(Waits.Resolution::port).isEqualTo("received");
	}

	private String testStep(com.example.flowstate.workflow.Workflow workflow, String sample) throws Exception {
		var request = new java.util.HashMap<String, Object>(Map.of("name", workflow.name(), "connector", "generic",
				"secretEnv", "PAY_WEBHOOK_SECRET", "nodes", workflow.graph().nodes(), "edges", workflow.graph().edges(),
				"node", "payment", "body", "{\"order_id\":\"A-1\"}", "outputs", Map.of()));
		if (sample != null) {
			request.put("waitSample", sample);
		}
		return mvc.perform(post("/api/test-step").with(user("owner")).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
				.andReturn().getResponse().getContentAsString();
	}

	private String problems(Node node) {
		return validator.check(new WorkflowDraft("x", "generic", "PAY_WEBHOOK_SECRET", List.of(node), List.of()))
				.stream().map(Validator.Problem::message).reduce("", (a, b) -> a + "; " + b);
	}

	private static Node wait(String secret, String match, String equals, String timeout) {
		return new Node("w", "wait",
				Map.of("secret-env", secret, "match", match, "equals", equals, "timeout", timeout));
	}
}
