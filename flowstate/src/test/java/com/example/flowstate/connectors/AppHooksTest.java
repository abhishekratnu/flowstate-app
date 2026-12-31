package com.example.flowstate.connectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.connector.Hmac;

import tools.jackson.databind.json.JsonMapper;

/** Each app's template, made and sent to as the app would. */
@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "FLOWSTATE_INSTAGRAM_VERIFY_TOKEN=agreed",
		"flowstate.public-url=https://flow.example.com/",
		"INSTAGRAM_WEBHOOK_SECRET=" + AppHooksTest.INSTAGRAM, "HUBSPOT_WEBHOOK_SECRET=" + AppHooksTest.HUBSPOT })
class AppHooksTest {

	static final String INSTAGRAM = "0123456789abcdef0123456789abcdef";
	static final String HUBSPOT = "11111111-2222-3333-4444-555555555555";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from workflow").update();
	}

	@Test
	void instagramChecksTheAddressWithAGet() throws Exception {
		var hook = fromTemplate("instagram-activity", "instagram", "INSTAGRAM_WEBHOOK_SECRET");

		mvc.perform(get(hook).param("hub.mode", "subscribe").param("hub.verify_token", "agreed")
				.param("hub.challenge", "1158201444")).andExpect(status().isOk())
				.andExpect(content().string("1158201444"));
		mvc.perform(get(hook).param("hub.mode", "subscribe").param("hub.verify_token", "guess")
				.param("hub.challenge", "1")).andExpect(status().isNotFound());
		mvc.perform(get("/hooks/nothing")).andExpect(status().isNotFound());
	}

	@Test
	void hubspotIsVerifiedAgainstThePublicAddress() throws Exception {
		var hook = fromTemplate("hubspot-changes", "hubspot", "HUBSPOT_WEBHOOK_SECRET");
		// without a Slack connection it could not be switched on through the API
		jdbc.sql("update workflow set enabled = true").update();
		var body = "[{\"eventId\":1,\"objectId\":3}]";
		var at = Long.toString(Instant.now().toEpochMilli());
		var signature = Base64.getEncoder().encodeToString(Hmac.sha256(HUBSPOT,
				("POSThttps://flow.example.com" + hook + body + at).getBytes(StandardCharsets.UTF_8)));

		for (var attempt = 0; attempt < 2; attempt++) {
			mvc.perform(post(hook).contentType(MediaType.APPLICATION_JSON).content(body)
					.header("X-HubSpot-Request-Timestamp", at).header("X-HubSpot-Signature-v3", signature))
					.andExpect(status().isAccepted());
		}

		assertThat(jdbc.sql("select count(*) from webhook_event").query(Long.class).single()).isOne();
	}

	private String fromTemplate(String template, String connector, String secretEnv) throws Exception {
		var made = mvc.perform(post("/api/templates/" + template).with(user("owner")).with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", template, "connector", connector, "secretEnv",
						secretEnv, "values", Map.of("connection", "slack", "channel", "C1")))))
				.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		assertThat(json.readTree(made).get("problems").toString()).doesNotContain("secret");
		return "/hooks/" + jdbc.sql("select hook_id from workflow").query(String.class).single();
	}
}
