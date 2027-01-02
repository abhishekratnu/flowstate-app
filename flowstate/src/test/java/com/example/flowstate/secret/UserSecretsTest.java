package com.example.flowstate.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.user.CurrentUser;

import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=",
		"SERVER_WEBHOOK_SECRET=whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz",
		"FLOWSTATE_SECRET_SERVER=only-the-owners", "flowstate.limits.secrets=3" })
class UserSecretsTest {

	private static final String ANN = "ann@example.com";
	private static final String BOB = "bob@example.com";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@Autowired
	CurrentUser current;

	@Autowired
	UserSecrets secrets;

	@BeforeEach
	void twoUsers() {
		jdbc.sql("delete from app_user where not owner").update();
		jdbc.sql("delete from user_secret").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("insert into app_user (login, password_hash) values (?, 'x'), (?, 'x')").params(ANN, BOB).update();
	}

	@Test
	void onlyNamesAreEverShownAndOnlyToTheirOwner() throws Exception {
		save(ANN, "API", "s3cret-of-ann").andExpect(status().isNoContent());

		assertThat(body(ANN, get("/api/secrets"))).contains("API").doesNotContain("s3cret-of-ann");
		assertThat(body(BOB, get("/api/secrets"))).doesNotContain("API");
		assertThat(body(ANN, get("/api/catalog"))).contains("API").doesNotContain("s3cret-of-ann");
		var stored = jdbc.sql("select value from user_secret").query(byte[].class).single();
		assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("s3cret-of-ann");

		as(BOB, delete("/api/secrets/API")).andExpect(status().isNotFound());
		as(ANN, delete("/api/secrets/API")).andExpect(status().isNoContent());
		assertThat(body(ANN, get("/api/secrets"))).doesNotContain("API");
	}

	@Test
	void anExpressionReadsOnesOwnSecret() throws Exception {
		save(ANN, "API", "of-ann");
		save(BOB, "API", "of-bob");

		assertThat(current.as(id(ANN), () -> secrets.forExpression("API"))).contains("of-ann");
		assertThat(current.as(id(BOB), () -> secrets.forExpression("API"))).contains("of-bob");
	}

	@Test
	void theServersVariablesAreTheOwnersAlone() throws Exception {
		assertThat(current.as(id(ANN), () -> secrets.forExpression("SERVER"))).isEmpty();
		assertThat(current.as(id(ANN), () -> secrets.signing("SERVER_WEBHOOK_SECRET"))).isEmpty();
		assertThat(current.as(id(ANN), () -> secrets.signing("PATH"))).isEmpty();
		assertThat(body(ANN, get("/api/catalog"))).doesNotContain("SERVER").doesNotContain("PATH");

		assertThat(current.as(current.ownerId(), () -> secrets.forExpression("SERVER"))).contains("only-the-owners");
		assertThat(body(IntegrationTest.USERNAME, get("/api/catalog"))).contains("SERVER_WEBHOOK_SECRET");
	}

	@Test
	void aWorkflowIsSignedForWithItsOwnersSecret() throws Exception {
		var draft = json.writeValueAsString(Map.of("name", "in", "connector", "generic", "secretEnv",
				"MY_WEBHOOK_SECRET", "nodes", List.of(Map.of("id", "a", "type", "log", "config", Map.of(),
						"position", Map.of("x", 0, "y", 0))), "edges", List.of()));
		var created = json.readTree(body(ANN,
				post("/api/workflows").contentType(MediaType.APPLICATION_JSON).content(draft)));
		var enable = post("/api/workflows/" + created.get("id").asLong() + "/enable");

		// not yet saved, and Bob's does not count
		save(BOB, "MY_WEBHOOK_SECRET", "whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz");
		as(ANN, enable).andExpect(status().isBadRequest());

		save(ANN, "MY_WEBHOOK_SECRET", "whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz");
		as(ANN, post("/api/workflows/" + created.get("id").asLong() + "/enable")).andExpect(status().isOk());
		// a signature that does not match is refused, which takes the stored secret to find out
		mvc.perform(post(created.get("hookPath").asString()).header("webhook-id", "1")
				.header("webhook-timestamp", "1").header("webhook-signature", "v1,bad").content("{}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void namesValuesAndNumberAreLimited() throws Exception {
		save(ANN, "lower", "x").andExpect(status().isBadRequest());
		save(ANN, "EMPTY", " ").andExpect(status().isBadRequest());
		save(ANN, "BIG", "x".repeat(5000)).andExpect(status().isBadRequest());
		for (var name : List.of("A", "B", "C")) {
			save(ANN, name, "x").andExpect(status().isNoContent());
		}
		save(ANN, "D", "x").andExpect(status().isBadRequest());
		// changing one there is, is not one more
		save(ANN, "A", "y").andExpect(status().isNoContent());
	}

	private long id(String login) {
		return jdbc.sql("select id from app_user where login = ?").param(login).query(Long.class).single();
	}

	private ResultActions save(String who, String name, String value) throws Exception {
		return as(who, put("/api/secrets/" + name).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("value", value))));
	}

	private ResultActions as(String who, MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.with(user(who)).with(csrf()));
	}

	private String body(String who, MockHttpServletRequestBuilder request) throws Exception {
		return as(who, request).andReturn().getResponse().getContentAsString();
	}
}
