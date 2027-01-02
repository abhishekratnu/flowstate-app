package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThat;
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

import java.util.regex.Pattern;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.example.flowstate.IntegrationTest;

@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "flowstate.signup.open=true", "spring.mail.host=mail.test",
		"flowstate.mail.from=flow@example.com", "flowstate.public-url=https://flow.example.com",
		"flowstate.login.max-attempts=50", "flowstate.operator.name=Test Operator",
		"flowstate.contact-email=help@example.com" })
class AccountTest {

	private static final String PASSWORD = "a-long-enough-password";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	JavaMailSender mail;

	@BeforeEach
	void reset() {
		jdbc.sql("delete from account_token").update();
		jdbc.sql("delete from app_user where not owner").update();
		Mockito.when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
	}

	@Test
	void theOwnerIsTheFirstUser() {
		assertThat(jdbc.sql("select login from app_user where owner").query(String.class).single())
				.isEqualTo(IntegrationTest.USERNAME);
	}

	@Test
	void anAccountIsMadeThroughTheLinkInTheEmail() throws Exception {
		var token = ask("/signup", "New@Example.com");
		assertThat(users()).isZero();

		setPassword(token, PASSWORD).andExpect(status().isOk());

		mvc.perform(formLogin().user("new@example.com").password(PASSWORD)).andExpect(authenticated());
		mvc.perform(formLogin().user("NEW@example.com").password(PASSWORD)).andExpect(authenticated());
		assertThat(jdbc.sql("select password_hash from app_user where not owner").query(String.class).single())
				.doesNotContain(PASSWORD);
	}

	@Test
	void aLinkWorksOnceAndNotAfterItExpires() throws Exception {
		var token = ask("/signup", "a@example.com");
		setPassword(token, PASSWORD).andExpect(status().isOk());
		setPassword(token, "another-long-password").andExpect(status().isBadRequest());

		var late = ask("/signup", "b@example.com");
		jdbc.sql("update account_token set expires_at = now() - interval '1 second'").update();
		setPassword(late, PASSWORD).andExpect(status().isBadRequest());
		assertThat(users()).isOne();
	}

	@Test
	void aShortPasswordIsRefusedAndTheLinkStillWorks() throws Exception {
		var token = ask("/signup", "a@example.com");

		setPassword(token, "short").andExpect(status().isBadRequest());
		setPassword(token, "x".repeat(73)).andExpect(status().isBadRequest());
		setPassword(token, PASSWORD).andExpect(status().isOk());
	}

	@Test
	void aForgottenPasswordIsReplaced() throws Exception {
		setPassword(ask("/signup", "a@example.com"), PASSWORD);
		jdbc.sql("delete from account_token").update();
		Mockito.clearInvocations(mail);

		setPassword(ask("/forgot", "a@example.com"), "the-second-password").andExpect(status().isOk());

		mvc.perform(formLogin().user("a@example.com").password(PASSWORD)).andExpect(unauthenticated());
		mvc.perform(formLogin().user("a@example.com").password("the-second-password")).andExpect(authenticated());
	}

	@Test
	void theAnswerDoesNotSayWhoHasAnAccount() throws Exception {
		mvc.perform(post("/forgot").with(csrf()).param("email", "nobody@example.com")).andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("Check your email")));
		mvc.perform(post("/forgot").with(csrf()).param("email", IntegrationTest.USERNAME)).andExpect(status().isOk());

		Mockito.verify(mail, Mockito.after(300).never()).send(any(MimeMessage.class));
	}

	@Test
	void oneAddressIsNotFloodedWithEmail() throws Exception {
		ask("/signup", "a@example.com");
		mvc.perform(post("/signup").with(csrf()).param("email", "a@example.com").param("agree", "yes"))
				.andExpect(status().isOk());

		Mockito.verify(mail, Mockito.after(300).times(1)).send(any(MimeMessage.class));
	}

	@Test
	void anAccountCanBeDeletedWithItsPasswordButNotTheOwners() throws Exception {
		setPassword(ask("/signup", "a@example.com"), PASSWORD);

		mvc.perform(post("/account/delete").with(user("a@example.com")).with(csrf()).param("password", "wrong"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/account/delete").with(user(IntegrationTest.USERNAME)).with(csrf())
				.param("password", IntegrationTest.PASSWORD)).andExpect(status().isBadRequest());
		assertThat(users()).isOne();

		mvc.perform(post("/account/delete").with(user("a@example.com")).with(csrf()).param("password", PASSWORD))
				.andExpect(status().is3xxRedirection());
		assertThat(users()).isZero();
	}

	@Test
	void theLoginPageLinksToSigningUp() throws Exception {
		mvc.perform(get("/login")).andExpect(content().string(Matchers.containsString("href=\"/signup\"")));
		mvc.perform(get("/signup")).andExpect(status().isOk());
		mvc.perform(get("/account")).andExpect(status().is3xxRedirection());
	}

	@Test
	void nobodySignsUpWithoutAgreeing() throws Exception {
		mvc.perform(get("/signup")).andExpect(content().string(Matchers.allOf(Matchers.containsString("name=\"agree\""),
				Matchers.containsString("href=\"/terms\""), Matchers.containsString("href=\"/privacy\""))));

		mvc.perform(post("/signup").with(csrf()).param("email", "a@example.com")).andExpect(status().isBadRequest());

		Mockito.verify(mail, Mockito.after(300).never()).send(any(MimeMessage.class));
	}

	@Test
	void theTermsAndPrivacyPagesNameWhoRunsIt() throws Exception {
		for (var page : new String[] { "/terms", "/privacy" }) {
			mvc.perform(get(page)).andExpect(status().isOk()).andExpect(content().string(Matchers.allOf(
					Matchers.containsString("Test Operator"), Matchers.containsString("help@example.com"))));
		}
	}

	private long users() {
		return jdbc.sql("select count(*) from app_user where not owner").query(Long.class).single();
	}

	private String ask(String path, String email) throws Exception {
		Mockito.clearInvocations(mail);
		mvc.perform(post(path).with(csrf()).param("email", email).param("agree", "yes")).andExpect(status().isOk());
		var sent = ArgumentCaptor.forClass(MimeMessage.class);
		Mockito.verify(mail, Mockito.timeout(5000)).send(sent.capture());
		var found = Pattern.compile("https://flow\\.example\\.com/password\\?token=([A-Za-z0-9_-]+)")
				.matcher((String) sent.getValue().getContent());
		assertThat(found.find()).isTrue();
		return found.group(1);
	}

	private ResultActions setPassword(String token, String password) throws Exception {
		return mvc.perform(post("/password").with(csrf()).param("token", token).param("password", password));
	}
}
