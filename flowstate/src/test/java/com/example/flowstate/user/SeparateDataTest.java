package com.example.flowstate.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Two accounts: neither can see or touch anything of the other's. */
@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=",
		"SHARED_WEBHOOK_SECRET=whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz" })
class SeparateDataTest {

	private static final String ANN = "ann@example.com";
	private static final String BOB = "bob@example.com";

	@Autowired
	MockMvc mvc;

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
		jdbc.sql("insert into app_user (login, password_hash) values (?, 'x'), (?, 'x')").params(ANN, BOB).update();
		// a server variable is the owner's alone, so each saves a signing secret
		for (var who : List.of(ANN, BOB)) {
			try {
				as(who, put("/api/secrets/SHARED_WEBHOOK_SECRET").contentType(MediaType.APPLICATION_JSON)
						.content("{\"value\":\"whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz\"}"));
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}
	}

	@Test
	void workflowsAreSeenAndChangedByTheirOwnerOnly() throws Exception {
		var id = workflow(ANN, "mine");

		assertThat(read(BOB, get("/api/workflows"))).isEmpty();
		var one = "/api/workflows/" + id;
		for (var request : List.of(get(one), get(one + "/versions"), get(one + "/versions/1"), get(one + "/export"),
				get(one + "/sample"), post(one + "/listen"), post(one + "/enable"), post(one + "/disable"),
				post(one + "/test-run"), post(one + "/run"), delete(one),
				put(one).contentType(MediaType.APPLICATION_JSON).content(draft("theirs", 1)))) {
			as(BOB, request).andExpect(status().isNotFound());
		}
		assertThat(as(BOB, get("/api/workflows/export")).andReturn().getResponse().getContentAsString())
				.doesNotContain("mine");
		assertThat(read(ANN, get("/api/workflows"))).hasSize(1);
		assertThat(read(ANN, get(one)).get("name").asString()).isEqualTo("mine");
	}

	@Test
	void twoUsersMayUseTheSameNames() throws Exception {
		workflow(ANN, "orders");
		workflow(BOB, "orders");
		connection(ANN, "crm");
		connection(BOB, "crm");

		assertThat(read(ANN, get("/api/workflows"))).hasSize(1);
		assertThat(read(ANN, get("/api/connections")).get("connections")).hasSize(1);
	}

	@Test
	void connectionsAreTheirOwnersOnly() throws Exception {
		var id = connection(ANN, "crm");

		assertThat(read(BOB, get("/api/connections")).get("connections")).isEmpty();
		assertThat(read(BOB, get("/api/catalog")).get("connections")).isEmpty();
		as(BOB, delete("/api/connections/" + id)).andExpect(status().isNotFound());
		as(BOB, put("/api/connections/" + id + "/key").contentType(MediaType.APPLICATION_JSON)
				.content("{\"key\":\"stolen\"}")).andExpect(status().isNotFound());
		assertThat(read(ANN, get("/api/connections")).get("connections")).hasSize(1);
	}

	@Test
	void runsAreTheirOwnersOnly() throws Exception {
		var workflow = workflow(ANN, "mine");
		var run = read(ANN, post("/api/workflows/" + workflow + "/test-run")).get("runId").asLong();
		jdbc.sql("update run set status = 'parked'").update();

		assertThat(read(BOB, get("/api/runs"))).isEmpty();
		assertThat(read(BOB, get("/api/runs?workflowId=" + workflow))).isEmpty();
		as(BOB, get("/api/runs/" + run)).andExpect(status().isNotFound());
		as(BOB, post("/api/runs/" + run + "/replay")).andExpect(status().isNotFound());
		as(BOB, get("/api/runs/" + run + "/undo")).andExpect(status().isNotFound());
		as(BOB, post("/api/runs/" + run + "/undo")).andExpect(status().isNotFound());
		as(BOB, post("/api/runs/" + run + "/undo/actions/1").contentType(MediaType.APPLICATION_JSON)
				.content("{\"decision\":\"done\"}")).andExpect(status().isNotFound());
		assertThat(jdbc.sql("select status from run").query(String.class).single()).isEqualTo("parked");
		assertThat(read(ANN, get("/api/runs"))).hasSize(1);
	}

	@Test
	void anAccountTakesItsDataWithIt() throws Exception {
		var workflow = workflow(ANN, "mine");
		as(ANN, post("/api/workflows/" + workflow + "/test-run")).andExpect(status().isCreated());
		connection(ANN, "crm");
		workflow(BOB, "keep");

		jdbc.sql("delete from app_user where login = ?").param(ANN).update();

		for (var table : List.of("webhook_event", "run", "connection")) {
			assertThat(jdbc.sql("select count(*) from " + table).query(Long.class).single()).as(table).isZero();
		}
		assertThat(jdbc.sql("select name from workflow").query(String.class).list()).containsExactly("keep");
	}

	private String draft(String name, Integer version) {
		return json.writeValueAsString(Map.of("name", name, "connector", "generic", "secretEnv",
				"SHARED_WEBHOOK_SECRET", "nodes", List.of(Map.of("id", "a", "type", "log", "config", Map.of(),
						"position", Map.of("x", 0, "y", 0))), "edges", List.of())).replaceFirst("\\{",
				version == null ? "{" : "{\"version\":" + version + ",");
	}

	private long workflow(String who, String name) throws Exception {
		return read(who, post("/api/workflows").contentType(MediaType.APPLICATION_JSON).content(draft(name, null)))
				.get("id").asLong();
	}

	private long connection(String who, String name) throws Exception {
		return read(who, post("/api/connections").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("app", "generic", "name", name, "key", "k3y",
						"hosts", List.of("api.example.com"))))).get("id").asLong();
	}

	private org.springframework.test.web.servlet.ResultActions as(String who, MockHttpServletRequestBuilder request)
			throws Exception {
		return mvc.perform(request.with(user(who)).with(csrf()));
	}

	private JsonNode read(String who, MockHttpServletRequestBuilder request) throws Exception {
		return json.readTree(as(who, request).andReturn().getResponse().getContentAsString());
	}
}
