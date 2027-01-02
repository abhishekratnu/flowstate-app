package com.example.flowstate.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.user.CurrentUser;

import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@Import(NoWorker.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = { "spring.mail.host=mail.test", "flowstate.mail.from=flow@example.com",
		"flowstate.limits.workflows=2", "flowstate.limits.events-per-day=2", "flowstate.limits.storage-bytes=2000",
		"flowstate.limits.emails-per-day=2", "flowstate.limits.runs-at-once=1",
		"SHARED_WEBHOOK_SECRET=whsec_dGVzdC1vbmx5LXdlYmhvb2stc2VjcmV0LTMyLWJ5dGVz" })
class LimitsTest {

	private static final String ANN = "ann@example.com";
	private static final String PASSWORD = "a-long-enough-password";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper json;

	@Autowired
	CurrentUser current;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	List<Step> steps;

	@Autowired
	FairShare fairShare;

	@Autowired
	com.example.flowstate.waiting.Waits waits;

	@MockitoBean
	JavaMailSender mail;

	private long ann;

	@BeforeEach
	void oneUser() {
		jdbc.sql("delete from app_user where not owner").update();
		jdbc.sql("delete from workflow").update();
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from sent_email").update();
		jdbc.sql("delete from wait_event").update();
		ann = jdbc.sql("insert into app_user (login, password_hash) values (?, ?) returning id")
				.params(ANN, encoder.encode(PASSWORD)).query(Long.class).single();
		Mockito.when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
	}

	@Test
	void workflowsAreLimited() throws Exception {
		create(ANN, "one").andExpect(status().isCreated());
		create(ANN, "two").andExpect(status().isCreated());
		create(ANN, "three").andExpect(status().isBadRequest());
		for (var name : List.of("one", "two", "three")) {
			create(IntegrationTest.USERNAME, name).andExpect(status().isCreated());
		}
	}

	@Test
	void runsADayAreLimited() throws Exception {
		var run = scheduled(ANN);

		as(ANN, post(run)).andExpect(status().isCreated());
		as(ANN, post(run)).andExpect(status().isCreated());
		as(ANN, post(run)).andExpect(status().isBadRequest());
	}

	@Test
	void storedDataIsLimited() throws Exception {
		var run = scheduled(ANN);
		jdbc.sql("""
				insert into webhook_event (workflow, event_id, body, owner_id, received_at)
				values ('old', 'old', ?, ?, now() - interval '3 days')""").params(new byte[3000], ann).update();

		as(ANN, post(run)).andExpect(status().isBadRequest());
	}

	@Test
	void eventsForAWaitCountAsStoredData() throws Exception {
		current.as(ann, () -> {
			waits.receive("a".repeat(64), "1", new byte[3000]);
			return null;
		});

		as(ANN, post(scheduled(ANN))).andExpect(status().isBadRequest());
	}

	@Test
	void anotherUsersEmailGoesOnlyToThemselves() throws Exception {
		send(ann, ANN.toUpperCase());

		assertThatThrownBy(() -> send(ann, "else@example.com")).hasMessageContaining("your own address");
		assertThatThrownBy(() -> send(ann, ANN + ", else@example.com")).hasMessageContaining("your own address");
		Mockito.verify(mail, Mockito.times(1)).send(any(MimeMessage.class));

		send(ann, ANN);
		assertThatThrownBy(() -> send(ann, ANN)).hasMessageContaining("emails");

		send(current.ownerId(), "else@example.com");
	}

	@Test
	void aSuspendedAccountCanDoNothing() throws Exception {
		var created = json.readTree(create(ANN, "in").andReturn().getResponse().getContentAsString());
		as(ANN, post("/api/workflows/" + created.get("id").asLong() + "/enable"));
		jdbc.sql("update workflow set enabled = true").update();
		var hook = created.get("hookPath").asString();
		mvc.perform(formLogin().user(ANN).password(PASSWORD)).andExpect(authenticated());

		// only the owner may
		as(ANN, post("/account/suspend").param("login", ANN)).andExpect(status().isForbidden());
		as(IntegrationTest.USERNAME, get("/account")).andExpect(content().string(
				org.hamcrest.Matchers.containsString(ANN)));
		as(IntegrationTest.USERNAME, post("/account/suspend").param("login", ANN));

		mvc.perform(formLogin().user(ANN).password(PASSWORD)).andExpect(unauthenticated());
		mvc.perform(post(hook).content("{}")).andExpect(status().isNotFound());

		as(IntegrationTest.USERNAME, post("/account/restore").param("login", ANN));
		mvc.perform(formLogin().user(ANN).password(PASSWORD)).andExpect(authenticated());
	}

	@Test
	void oneAccountCannotHoldEveryWorker() {
		assertThat(fairShare.start(ann)).isTrue();
		assertThat(fairShare.start(ann)).isFalse();
		fairShare.finish(ann);
		assertThat(fairShare.start(ann)).isTrue();
		fairShare.finish(ann);
	}

	private void send(long who, String to) throws Exception {
		var email = steps.stream().filter(step -> step.type().equals("email")).findFirst().orElseThrow();
		Map<String, Object> config = Map.of("to", to, "subject", "s", "body", "b");
		current.as(who, () -> email.run(new StepContext("w", 1, "a", new byte[0], config, root -> null)));
	}

	private ResultActions create(String who, String name) throws Exception {
		var draft = json.writeValueAsString(Map.of("name", name, "connector", "generic", "secretEnv",
				"SHARED_WEBHOOK_SECRET", "nodes", List.of(Map.of("id", "a", "type", "log", "config", Map.of(),
						"position", Map.of("x", 0, "y", 0))), "edges", List.of()));
		return as(who, post("/api/workflows").contentType(MediaType.APPLICATION_JSON).content(draft));
	}

	/** The address that runs, by hand, a workflow of this account. */
	private String scheduled(String who) throws Exception {
		var draft = json.writeValueAsString(Map.of("name", "timed", "trigger", Map.of("type", "manual"), "nodes",
				List.of(Map.of("id", "a", "type", "log", "config", Map.of(), "position", Map.of("x", 0, "y", 0))),
				"edges", List.of()));
		var created = as(who, post("/api/workflows").contentType(MediaType.APPLICATION_JSON).content(draft))
				.andReturn().getResponse().getContentAsString();
		return "/api/workflows/" + json.readTree(created).get("id").asLong() + "/test-run";
	}

	private ResultActions as(String who, MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.with(user(who)).with(csrf()));
	}
}
