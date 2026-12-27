package com.example.flowstate.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.Workflows;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Workflow;

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
class RunApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	EventIntake intake;

	@Autowired
	JdbcClient jdbc;

	long runId;

	@BeforeEach
	void oneParkedRun() {
		jdbc.sql("delete from webhook_event").update();
		runId = intake.accept(Workflows.line(1000, "orders", new Workflow.Step("log")), "evt_1",
				"hello".getBytes(StandardCharsets.UTF_8)).orElseThrow();
		jdbc.sql("delete from scheduled_tasks").update();
		jdbc.sql("update run set status = 'parked'").update();
		jdbc.sql("""
				insert into run_step (run_id, node_id, type, status, attempts, error)
				values (?, 'step1', 'log', 'failed', 5, 'boom')""").param(runId).update();
	}

	@Test
	void pagesNeedTheOwnerAndAreAllTheEditor() throws Exception {
		for (var path : List.of("/", "/runs", "/runs/" + runId, "/workflows/1")) {
			mvc.perform(get(path).accept(MediaType.TEXT_HTML)).andExpect(redirectedUrl("/login"));
			mvc.perform(get(path).with(user("owner"))).andExpect(forwardedUrl("/index.html"));
		}
	}

	@Test
	void theApiNeedsTheOwner() throws Exception {
		mvc.perform(get("/api/runs")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/runs/" + runId)).andExpect(status().isUnauthorized());
	}

	@Test
	void listAndDetail() throws Exception {
		mvc.perform(get("/api/runs").with(user("owner"))).andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].workflow").value("orders"))
				.andExpect(jsonPath("$[0].status").value("parked"));
		mvc.perform(get("/api/runs/" + runId).with(user("owner")))
				.andExpect(jsonPath("$.steps[0].error").value("boom"))
				.andExpect(jsonPath("$.steps[0].attempts").value(5))
				.andExpect(jsonPath("$.nodes[0].type").value("log"))
				.andExpect(jsonPath("$.body").value("hello"));
		mvc.perform(get("/api/runs/999999999").with(user("owner"))).andExpect(status().isNotFound());
	}

	@Test
	void replayQueuesTheRunAgain() throws Exception {
		mvc.perform(post("/api/runs/" + runId + "/replay").with(user("owner")).with(csrf()))
				.andExpect(jsonPath("$.run.status").value("queued"));

		assertThat(jobs()).isOne();
	}

	@Test
	void replayNeedsTheCsrfTokenAndTheLogin() throws Exception {
		mvc.perform(post("/api/runs/" + runId + "/replay").with(user("owner"))).andExpect(status().isForbidden());
		mvc.perform(post("/api/runs/" + runId + "/replay").with(csrf())).andExpect(status().isUnauthorized());

		assertThat(jobs()).isZero();
	}

	private long jobs() {
		return jdbc.sql("select count(*) from scheduled_tasks").query(Long.class).single();
	}
}
