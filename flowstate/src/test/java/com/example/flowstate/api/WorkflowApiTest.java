package com.example.flowstate.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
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

import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = "API_SECRET=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=")
class WorkflowApiTest {

	private static final String YAML = "application/yaml";

	private static final String DRAFT = """
			{"name": "orders", "connector": "generic", "secretEnv": "API_SECRET",
			 "nodes": [{"id": "a", "type": "log", "position": {"x": 5, "y": 7}}], "edges": []}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
	}

	@Test
	void needsTheOwnerAndTheCsrfToken() throws Exception {
		mvc.perform(get("/api/workflows")).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/workflows").with(csrf()).content(DRAFT)).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/workflows").with(user("owner")).content(DRAFT)).andExpect(status().isForbidden());

		assertThat(count("workflow")).isZero();
		mvc.perform(get("/api/csrf").with(user("owner")))
				.andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN"))
				.andExpect(jsonPath("$.token").isNotEmpty());
	}

	@Test
	void aNewWorkflowIsOffAndHasARandomHook() throws Exception {
		perform(post("/api/workflows").content(DRAFT))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.enabled").value(false))
				.andExpect(jsonPath("$.version").value(1))
				.andExpect(jsonPath("$.hookPath", matchesPattern("/hooks/[0-9a-f]{64}")))
				.andExpect(jsonPath("$.nodes[0].position.y").value(7.0));
		perform(get("/api/workflows")).andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].name").value("orders"));
	}

	@Test
	void anUnfinishedWorkflowCanBeSavedButNotSwitchedOn() throws Exception {
		var answer = perform(post("/api/workflows").content(DRAFT.replace("\"log\"", "\"filter\"")))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.problems[0].node").value("a"))
				.andExpect(jsonPath("$.problems[0].message", containsString("when")))
				.andReturn().getResponse().getContentAsString();
		var id = json.readTree(answer).get("id").asLong();

		perform(post("/api/workflows/" + id + "/enable")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].node").value("a"));
		perform(post("/api/workflows/" + id + "/test-run")).andExpect(status().isBadRequest());
		perform(get("/api/workflows/" + id)).andExpect(jsonPath("$.enabled").value(false));
	}

	@Test
	void aWorkflowThatIsOnCannotBeSavedWithProblems() throws Exception {
		var id = create();
		perform(post("/api/workflows/" + id + "/enable"));

		perform(put("/api/workflows/" + id)
				.content(DRAFT.replace("\"log\"", "\"filter\"").replaceFirst("\\{", "{\"version\": 1, ")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].node").value("a"));

		perform(get("/api/workflows/" + id)).andExpect(jsonPath("$.version").value(1));
	}

	@Test
	void anEmptyDraftIsFineButABrokenShapeOrUnknownFieldIsNot() throws Exception {
		perform(post("/api/workflows").content("{\"name\": \"empty\"}")).andExpect(status().isCreated());
		for (var bad : java.util.List.of("{", "{\"name\": \"\"}", DRAFT.replace("\"edges\"", "\"egdes\""),
				DRAFT.replace("\"edges\": []", "\"edges\": [{\"from\": \"a\", \"to\": \"a\"}]"),
				DRAFT.replace("\"edges\": []", "\"edges\": [{\"from\": \"a\", \"to\": \"x\"}]"))) {
			perform(post("/api/workflows").content(bad)).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.errors[0].message").isNotEmpty());
		}

		assertThat(count("workflow")).isOne();
	}

	/** What curl sends unless told otherwise; the body would arrive mangled. */
	@Test
	void aBodySentAsAFormIsRefused() throws Exception {
		for (var path : java.util.List.of("/api/workflows", "/api/workflows/import")) {
			perform(post(path).contentType(MediaType.APPLICATION_FORM_URLENCODED).content(DRAFT))
					.andExpect(status().isUnsupportedMediaType());
		}
	}

	@Test
	void namesAreUnique() throws Exception {
		create();
		perform(post("/api/workflows").content(DRAFT)).andExpect(status().isConflict());
	}

	/** The editor sends back the trigger as it was given. */
	@Test
	void aWorkflowCanBeSavedAgainWithTheTriggerAsItWasRead() throws Exception {
		var id = create();
		var read = perform(get("/api/workflows/" + id)).andReturn().getResponse().getContentAsString();
		var trigger = tools.jackson.databind.json.JsonMapper.builder().build().readTree(read).get("trigger");

		perform(put("/api/workflows/" + id)
				.content(DRAFT.replaceFirst("\\{", "{\"version\": 1, \"trigger\": " + trigger + ", ")))
				.andExpect(status().isOk());
		assertThat(trigger.propertyNames()).containsExactly("type");
	}

	@Test
	void eachSaveIsANewVersionAndTheOldOnesStay() throws Exception {
		var id = create();
		var renamed = DRAFT.replace("\"orders\"", "\"sales\"").replaceFirst("\\{", "{\"version\": 1, ");

		perform(put("/api/workflows/" + id).content(renamed)).andExpect(status().isOk())
				.andExpect(jsonPath("$.version").value(2))
				.andExpect(jsonPath("$.name").value("sales"));
		// someone still holding version 1 must not overwrite version 2
		perform(put("/api/workflows/" + id).content(renamed)).andExpect(status().isConflict());

		perform(get("/api/workflows/" + id + "/versions")).andExpect(jsonPath("$", hasSize(2)));
		perform(get("/api/workflows/" + id + "/versions/1")).andExpect(jsonPath("$.name").value("orders"));
		perform(get("/api/workflows/" + id + "/versions/9")).andExpect(status().isNotFound());
	}

	@Test
	void theHookAnswersOnlyWhileTheWorkflowIsOn() throws Exception {
		var id = create();
		var path = hookPath(id);

		assertThat(send(path, "evt_1")).isEqualTo(404);
		perform(post("/api/workflows/" + id + "/enable")).andExpect(jsonPath("$.enabled").value(true));
		assertThat(send(path, "evt_1")).isEqualTo(202);
		perform(post("/api/workflows/" + id + "/disable")).andExpect(jsonPath("$.enabled").value(false));
		assertThat(send(path, "evt_2")).isEqualTo(404);

		assertThat(count("webhook_event")).isOne();
	}

	@Test
	void renamingDoesNotLetAnEventInTwice() throws Exception {
		var id = create();
		perform(post("/api/workflows/" + id + "/enable"));
		send(hookPath(id), "evt_1");

		perform(put("/api/workflows/" + id)
				.content(DRAFT.replace("\"orders\"", "\"sales\"").replaceFirst("\\{", "{\"version\": 1, ")));
		assertThat(send(hookPath(id), "evt_1")).isEqualTo(202);

		assertThat(count("webhook_event")).isOne();
	}

	@Test
	void deletingKeepsRunHistory() throws Exception {
		var id = create();
		perform(post("/api/workflows/" + id + "/enable"));
		var path = hookPath(id);
		send(path, "evt_1");

		perform(delete("/api/workflows/" + id)).andExpect(status().isNoContent());

		perform(get("/api/workflows/" + id)).andExpect(status().isNotFound());
		perform(delete("/api/workflows/" + id)).andExpect(status().isNotFound());
		assertThat(send(path, "evt_2")).isEqualTo(404);
		assertThat(count("run")).isOne();
		assertThat(count("workflow_version")).isZero();
	}

	@Test
	void exportedYamlCanBeImportedAgain() throws Exception {
		var id = create();
		var yaml = perform(get("/api/workflows/" + id + "/export")).andExpect(status().isOk())
				.andExpect(content().string(containsString("secret-env: API_SECRET")))
				.andReturn().getResponse().getContentAsString();
		var path = hookPath(id);
		perform(delete("/api/workflows/" + id));

		perform(post("/api/workflows/import").contentType(YAML).content(yaml)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].hookPath").value(path))
				.andExpect(jsonPath("$[0].enabled").value(false));
		// the same name again is a new version, not a second workflow
		perform(post("/api/workflows/import").contentType(YAML).content(yaml.replace("type: log", "type: set\n    with:\n      a: 1")))
				.andExpect(jsonPath("$[0].version").value(2));
		assertThat(count("workflow")).isOne();
	}

	@Test
	void anImportWithOneBadWorkflowChangesNothing() throws Exception {
		var yaml = """
				workflows:
				  - {name: good, connector: generic, secret-env: API_SECRET, steps: [{type: log}]}
				  - {name: bad, connector: generic, secret-env: API_SECRET, steps: [{type: nope}]}
				""";

		perform(post("/api/workflows/import").contentType(YAML).content(yaml)).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.errors[0].workflow").value("bad"));

		assertThat(count("workflow")).isZero();
	}

	private long create() throws Exception {
		var answer = perform(post("/api/workflows").content(DRAFT)).andReturn().getResponse().getContentAsString();
		return json.readTree(answer).get("id").asLong();
	}

	private String hookPath(long id) throws Exception {
		var answer = perform(get("/api/workflows/" + id)).andReturn().getResponse().getContentAsString();
		return json.readTree(answer).get("hookPath").asString();
	}

	private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
		// JSON unless the request already says otherwise
		var built = request.buildRequest(new org.springframework.mock.web.MockServletContext());
		if (built.getContentType() == null) {
			request.contentType(MediaType.APPLICATION_JSON);
		}
		return mvc.perform(request.with(user("owner")).with(csrf()));
	}

	private int send(String path, String eventId) throws Exception {
		var body = "{}".getBytes(StandardCharsets.UTF_8);
		var timestamp = Instant.now().getEpochSecond();
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("test-only-secret-number-one!!".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		mac.update((eventId + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
		return mvc.perform(post(path).content(body)
				.header("webhook-id", eventId)
				.header("webhook-timestamp", Long.toString(timestamp))
				.header("webhook-signature", "v1," + Base64.getEncoder().encodeToString(mac.doFinal(body))))
				.andReturn().getResponse().getStatus();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
