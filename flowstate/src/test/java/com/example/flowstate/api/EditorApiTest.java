package com.example.flowstate.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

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

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "API_SECRET=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=",
		"SHOP_WEBHOOK_SECRET=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=",
		"BROKEN_WEBHOOK_SECRET=not-a-key", "FLOWSTATE_SECRET_CATALOG=catalog-value" })
class EditorApiTest {

	private static final String DRAFT = """
			{"name": "orders", "connector": "generic", "secretEnv": "API_SECRET",
			 "nodes": [{"id": "a", "type": "log"}], "edges": []}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	String workflow;
	String hook;

	@BeforeEach
	void oneWorkflowThatIsOff() throws Exception {
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
		var created = read(perform(post("/api/workflows").content(DRAFT)));
		workflow = "/api/workflows/" + created.get("id").asLong();
		hook = created.get("hookPath").asString();
	}

	@Test
	void whileListeningOneEventIsCapturedWithoutRunningAWorkflowThatIsOff() throws Exception {
		perform(get(workflow + "/sample")).andExpect(jsonPath("$.body").isEmpty())
				.andExpect(jsonPath("$.listeningUntil").isEmpty());

		perform(post(workflow + "/listen")).andExpect(jsonPath("$.listeningUntil").isNotEmpty());
		// a stranger cannot supply the sample
		assertThat(mvc.perform(post(hook).content("{}")).andReturn().getResponse().getStatus()).isEqualTo(401);
		assertThat(send("evt_1")).isEqualTo(202);

		perform(get(workflow + "/sample")).andExpect(jsonPath("$.body").value("{}"))
				.andExpect(jsonPath("$.listeningUntil").isEmpty());
		assertThat(send("evt_2")).isEqualTo(404);
		assertThat(count("webhook_event")).isZero();
	}

	@Test
	void listeningToAWorkflowThatIsOnStillRunsTheEvent() throws Exception {
		perform(post(workflow + "/enable"));
		perform(post(workflow + "/listen"));

		send("evt_1");

		perform(get(workflow + "/sample")).andExpect(jsonPath("$.body").value("{}"));
		assertThat(count("run")).isOne();
	}

	@Test
	void listeningCanBeStopped() throws Exception {
		perform(post(workflow + "/listen"));
		perform(delete(workflow + "/listen")).andExpect(jsonPath("$.listeningUntil").isEmpty());

		assertThat(send("evt_1")).isEqualTo(404);
	}

	@Test
	void aTestRunUsesTheSampleEvenWhenTheWorkflowIsOff() throws Exception {
		perform(put(workflow + "/sample").contentType(MediaType.TEXT_PLAIN).content("{\"n\": 1}"))
				.andExpect(jsonPath("$.body").value("{\"n\": 1}"));

		var runId = read(perform(post(workflow + "/test-run")).andExpect(status().isCreated())).get("runId").asLong();

		var id = workflow.substring(workflow.lastIndexOf('/') + 1);
		perform(get("/api/runs/" + runId)).andExpect(jsonPath("$.run.workflowId").value(Integer.valueOf(id)))
				.andExpect(jsonPath("$.run.status").value("queued"))
				.andExpect(jsonPath("$.nodes[0].id").value("a"))
				.andExpect(jsonPath("$.body").value("{\"n\": 1}"));
		perform(get("/api/runs").param("workflowId", id)).andExpect(jsonPath("$", hasSize(1)));
		perform(get("/api/runs").param("workflowId", "-1")).andExpect(jsonPath("$", hasSize(0)));
	}

	@Test
	void oneStepCanBeTestedWithoutSavingAnything() throws Exception {
		var test = """
				{"name": "x", "nodes": [{"id": "a", "type": "log"},
				  {"id": "b", "type": "set", "config": {"v": "{{upper(steps.a.message)}} {{trigger.body.n}}"}}],
				 "edges": [{"from": "a", "to": "b"}], "node": "b", "body": "{\\"n\\": 1}", "outputs": OUTPUTS}""";

		perform(post("/api/test-step").content(test.replace("OUTPUTS", "{\"a\": {\"message\": \"hi\"}}")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.output.v").value("HI 1"))
				.andExpect(jsonPath("$.error").isEmpty());
		// the step before has not been tested
		perform(post("/api/test-step").content(test.replace("OUTPUTS", "{}"))).andExpect(status().isOk())
				.andExpect(jsonPath("$.error", containsString("steps.a.message")));
		perform(post("/api/test-step").content(test.replace("OUTPUTS", "{}").replace("upper", "nope")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].node").value("b"));

		assertThat(count("run")).isZero();
	}

	@Test
	void theCatalogNamesVariablesButNeverTheirValues() throws Exception {
		perform(get("/api/catalog")).andExpect(status().isOk())
				.andExpect(jsonPath("$.steps[?(@.type == 'http')].allowsSecrets").value(true))
				.andExpect(jsonPath("$.steps[?(@.type == 'http')].info.fields[1].name").value("url"))
				.andExpect(jsonPath("$.webhookSecrets.generic", hasItem("SHOP_WEBHOOK_SECRET")))
				// looks like a key, but is not named as a webhook secret; and the reverse
				.andExpect(jsonPath("$.webhookSecrets.generic", not(hasItem("API_SECRET"))))
				.andExpect(jsonPath("$.webhookSecrets.generic", not(hasItem("BROKEN_WEBHOOK_SECRET"))))
				.andExpect(jsonPath("$.secrets", hasItem("CATALOG")))
				.andExpect(content().string(not(containsString("whsec_"))))
				.andExpect(content().string(not(containsString("catalog-value"))));
	}

	private JsonNode read(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		var built = request.buildRequest(new org.springframework.mock.web.MockServletContext());
		if (built.getContentType() == null) {
			request.contentType(MediaType.APPLICATION_JSON);
		}
		return mvc.perform(request.with(user("owner")).with(csrf()));
	}

	private int send(String eventId) throws Exception {
		var body = "{}".getBytes(StandardCharsets.UTF_8);
		var timestamp = Instant.now().getEpochSecond();
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("test-only-secret-number-one!!".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		mac.update((eventId + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
		return mvc.perform(post(hook).content(body)
				.header("webhook-id", eventId)
				.header("webhook-timestamp", Long.toString(timestamp))
				.header("webhook-signature", "v1," + Base64.getEncoder().encodeToString(mac.doFinal(body))))
				.andReturn().getResponse().getStatus();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
