package com.example.flowstate.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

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

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
// the test does the checking itself
@TestPropertySource(properties = "flowstate.schedule.check-every=1h")
class ScheduleTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@Autowired
	ScheduleFirer firer;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
	}

	@Test
	void switchingOnSetsTheNextTimeAndSwitchingOffForgetsIt() throws Exception {
		var id = create("tick", schedule("0 9 * * *"));
		assertThat(count("workflow_schedule")).isZero();

		ok(post("/api/workflows/" + id + "/enable"));
		assertThat(nextAt(id)).isAfter(Instant.now()).isBefore(Instant.now().plus(Duration.ofHours(25)));

		ok(post("/api/workflows/" + id + "/disable"));
		assertThat(count("workflow_schedule")).isZero();
	}

	@Test
	void aDueScheduleStartsOneRunAndMovesOn() throws Exception {
		var id = enabled("tick", schedule("*/5 * * * *"));

		firer.fireDue();
		assertThat(count("run")).isZero();

		// as if the server had been down for a day: one run, not one for every time missed
		makeDue(id, Instant.now().minus(Duration.ofDays(1)));
		firer.fireDue();
		firer.fireDue();

		assertThat(count("run")).isEqualTo(1);
		assertThat(count("scheduled_tasks")).isEqualTo(1);
		assertThat(nextAt(id)).isAfter(Instant.now());
		var body = jdbc.sql("select body from webhook_event").query(byte[].class).single();
		assertThat(json.readTree(new String(body, StandardCharsets.UTF_8)).get("timeZone").asString()).isEqualTo("UTC");
	}

	@Test
	void savingKeepsTheNextTimeUnlessTheScheduleChanged() throws Exception {
		var id = enabled("tick", schedule("0 9 * * *"));
		var waiting = Instant.parse("2020-01-01T09:00:00Z");
		makeDue(id, waiting);

		ok(save(id, 1, "renamed", schedule("0 9 * * *")));
		assertThat(nextAt(id)).isEqualTo(waiting);

		ok(save(id, 2, "renamed", schedule("30 10 * * *")));
		assertThat(nextAt(id)).isAfter(Instant.now());

		ok(save(id, 3, "renamed", "{\"type\": \"manual\"}"));
		assertThat(count("workflow_schedule")).isZero();
	}

	@Test
	void deletingTakesTheScheduleWithIt() throws Exception {
		var id = enabled("tick", schedule("0 9 * * *"));

		mvc.perform(delete("/api/workflows/" + id).with(user("owner")).with(csrf())).andExpect(status().isNoContent());

		assertThat(count("workflow_schedule")).isZero();
	}

	@Test
	void aBadScheduleCanBeSavedButNotSwitchedOn() throws Exception {
		var id = create("tick", schedule("every morning"));

		assertThat(ok(get("/api/workflows/" + id)).get("problems").toString()).contains("five");
		mvc.perform(post("/api/workflows/" + id + "/enable").with(user("owner")).with(csrf()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void aScheduledWorkflowHasNoHookAndNeedsNoSecret() throws Exception {
		var id = enabled("tick", schedule("0 9 * * *"));
		var hook = ok(get("/api/workflows/" + id)).get("hookPath").asString();

		mvc.perform(post(hook).content("{}")).andExpect(status().isNotFound());
	}

	@Test
	void runNowStartsAManualOrScheduledWorkflowEvenWhileItIsOff() throws Exception {
		var id = create("press", "{\"type\": \"manual\"}");

		mvc.perform(post("/api/workflows/" + id + "/run").with(csrf())).andExpect(status().isUnauthorized());
		mvc.perform(post("/api/workflows/" + id + "/run").with(user("owner"))).andExpect(status().isForbidden());
		mvc.perform(post("/api/workflows/" + id + "/run").with(user("owner")).with(csrf()))
				.andExpect(status().isCreated());
		mvc.perform(post("/api/workflows/" + id + "/test-run").with(user("owner")).with(csrf()))
				.andExpect(status().isCreated());

		assertThat(count("run")).isEqualTo(2);
		var bodies = jdbc.sql("select convert_from(body, 'UTF8') from webhook_event").query(String.class).list();
		assertThat(bodies).allSatisfy(body -> assertThat(body).contains("firedAt"));
	}

	@Test
	void runNowIsNotForWebhooks() throws Exception {
		var id = ok(json(post("/api/workflows"), """
				{"name": "hooked", "connector": "generic", "secretEnv": "NOPE", "nodes": [{"id": "a", "type": "log"}]}"""))
				.get("id").asLong();

		mvc.perform(post("/api/workflows/" + id + "/run").with(user("owner")).with(csrf()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void theTriggerSurvivesExportAndImport() throws Exception {
		var id = enabled("tick", schedule("0 9 * * *"));
		var yaml = mvc.perform(get("/api/workflows/" + id + "/export").with(user("owner")))
				.andReturn().getResponse().getContentAsString();
		assertThat(yaml).contains("type: schedule", "0 9 * * *", "time-zone: UTC").doesNotContain("secret-env", "connector");

		mvc.perform(delete("/api/workflows/" + id).with(user("owner")).with(csrf()));
		mvc.perform(post("/api/workflows/import").with(user("owner")).with(csrf())
				.contentType("application/yaml").content(yaml)).andExpect(status().isOk());

		assertThat(jdbc.sql("select cron from workflow_schedule").query(String.class).single()).isEqualTo("0 9 * * *");
	}

	@Test
	void aWorkflowSavedBeforeThereWereTriggersIsAWebhook() throws Exception {
		var id = create("old", "{\"type\": \"manual\"}");
		jdbc.sql("update workflow_version set definition = definition - 'trigger' where workflow_id = ?").param(id).update();

		assertThat(ok(get("/api/workflows/" + id)).get("trigger").get("type").asString()).isEqualTo("webhook");
	}

	private static String schedule(String cron) {
		return "{\"type\": \"schedule\", \"cron\": \"" + cron + "\", \"timeZone\": \"UTC\"}";
	}

	private static String draft(String name, String trigger) {
		return "\"name\": \"" + name + "\", \"trigger\": " + trigger + ", \"nodes\": [{\"id\": \"a\", \"type\": \"log\"}]";
	}

	private long create(String name, String trigger) throws Exception {
		return ok(json(post("/api/workflows"), "{" + draft(name, trigger) + "}")).get("id").asLong();
	}

	private long enabled(String name, String trigger) throws Exception {
		var id = create(name, trigger);
		ok(post("/api/workflows/" + id + "/enable"));
		return id;
	}

	private MockHttpServletRequestBuilder save(long id, int version, String name, String trigger) {
		return json(put("/api/workflows/" + id), "{\"version\": " + version + ", " + draft(name, trigger) + "}");
	}

	private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
		return request.contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
		var response = mvc.perform(request.with(user("owner")).with(csrf())).andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 201);
		return json.readTree(response.getContentAsString());
	}

	private Instant nextAt(long id) {
		return jdbc.sql("select next_at from workflow_schedule where workflow_id = ?").param(id)
				.query((row, n) -> row.getObject(1, OffsetDateTime.class).toInstant()).single();
	}

	private void makeDue(long id, Instant at) {
		jdbc.sql("update workflow_schedule set next_at = ? where workflow_id = ?")
				.params(at.atOffset(ZoneOffset.UTC), id).update();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
