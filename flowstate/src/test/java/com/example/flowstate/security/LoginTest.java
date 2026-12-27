package com.example.flowstate.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;

@IntegrationTest
@AutoConfigureMockMvc
class LoginTest {

	@Autowired
	MockMvc mvc;

	@ParameterizedTest
	@ValueSource(strings = { "/", "/anything", "/settings", "/oauth/callback/x", "/hooksx/abc", "/error" })
	void browserWithoutLoginIsSentToTheLoginPage(String path) throws Exception {
		mvc.perform(get(path).accept(MediaType.TEXT_HTML))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));
	}

	@Test
	void loginPageIsOpen() throws Exception {
		mvc.perform(get("/login")).andExpect(status().isOk());
	}

	@Test
	void ownerCanLogIn() throws Exception {
		mvc.perform(formLogin().user(IntegrationTest.USERNAME).password(IntegrationTest.PASSWORD))
				.andExpect(authenticated().withUsername(IntegrationTest.USERNAME));
	}

	@Test
	void wrongPasswordIsRejected() throws Exception {
		mvc.perform(formLogin().user(IntegrationTest.USERNAME).password("wrong"))
				.andExpect(unauthenticated());
	}

	@Test
	void unknownUserIsRejected() throws Exception {
		mvc.perform(formLogin().user("someone").password(IntegrationTest.PASSWORD))
				.andExpect(unauthenticated());
	}

	@Test
	void postWithoutCsrfTokenIsRejectedEvenWhenLoggedIn() throws Exception {
		mvc.perform(post("/settings").with(user(IntegrationTest.USERNAME)))
				.andExpect(status().isForbidden());
	}

	@Test
	void postWithCsrfTokenButNoLoginIsSentToTheLoginPage() throws Exception {
		mvc.perform(post("/settings").with(csrf()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));
	}
}
