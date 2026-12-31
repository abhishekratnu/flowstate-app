package com.example.flowstate.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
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
import org.springframework.test.web.servlet.ResultActions;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "API_SECRET=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=",
		"spring.mail.host=localhost", "flowstate.mail.from=flowstate@example.com" })
class TemplateApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from workflow").update();
	}

	@Test
	void listsTheTemplatesWithTheirBlanks() throws Exception {
		mvc.perform(get("/api/templates")).andExpect(status().isUnauthorized());
		mvc.perform(get("/api/templates").with(user("owner")))
				.andExpect(jsonPath("$[*].id", contains("forward-webhook", "chat-alert", "form-submission",
						"route-by-priority", "daily-digest", "uptime-check", "delayed-follow-up", "slack-reply-mention",
						"slack-forward-messages", "github-new-issue", "stripe-payment", "hubspot-changes",
						"instagram-activity")))
				.andExpect(jsonPath("$[0].trigger").value("webhook"))
				.andExpect(jsonPath("$[4].trigger").value("schedule"));
	}

	@Test
	void everyTemplateCanBeSwitchedOnOnceItsBlanksAreFilled() throws Exception {
		for (var template : read(mvc.perform(get("/api/templates").with(user("owner"))))) {
			if (!template.get("connector").isNull()) {
				continue;
			}
			var values = new LinkedHashMap<String, String>();
			for (var blank : template.get("blanks")) {
				var name = blank.get("name").asString();
				var initial = blank.get("initial").asString();
				values.put(name, !initial.isEmpty() ? initial
						: name.equals("url") ? "https://api.example.com/in"
								: name.equals("to") ? "me@example.com" : "UTC");
			}
			var id = template.get("id").asString();
			var created = read(use(id, Map.of("name", id, "connector", "generic", "secretEnv", "API_SECRET",
					"values", values)).andExpect(status().isCreated()));

			assertThat(created.get("problems")).as(id).isEmpty();
			assertThat(created.get("enabled").asBoolean()).isFalse();
			assertThat(created.toString()).as(id).doesNotContain("[[");
			mvc.perform(post("/api/workflows/" + created.get("id").asLong() + "/enable")
					.with(user("owner")).with(csrf())).andExpect(status().isOk());
		}
	}

	@Test
	void everyBlankMustBeFilledAndNoOthers() throws Exception {
		use("forward-webhook", Map.of("name", "a", "values", Map.of())).andExpect(status().isBadRequest());
		use("forward-webhook", Map.of("name", "a", "values", Map.of("url", " "))).andExpect(status().isBadRequest());
		use("forward-webhook", Map.of("name", "a", "values", Map.of("url", "https://x.test", "other", "1")))
				.andExpect(status().isBadRequest());
		use("nothing", Map.of("name", "a", "values", Map.of())).andExpect(status().isNotFound());

		assertThat(jdbc.sql("select count(*) from workflow").query(Long.class).single()).isZero();
	}

	private ResultActions use(String template, Map<String, Object> request) throws Exception {
		return mvc.perform(post("/api/templates/" + template).with(user("owner")).with(csrf())
				.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)));
	}

	private JsonNode read(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}
}
