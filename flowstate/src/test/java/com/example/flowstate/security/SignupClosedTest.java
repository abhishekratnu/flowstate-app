package com.example.flowstate.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;

/** As it is unless switched on. */
@IntegrationTest
@AutoConfigureMockMvc
class SignupClosedTest {

	@Autowired
	MockMvc mvc;

	/** So that they can be read and approved before anyone can sign up. */
	@Test
	void theTermsAndPrivacyPagesCanBeReadAlready() throws Exception {
		mvc.perform(get("/privacy")).andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("30 days")));
		mvc.perform(get("/terms")).andExpect(status().isOk())
				.andExpect(content().string(Matchers.containsString("FLOWSTATE_CONTACT_EMAIL")));
	}

	@Test
	void thereIsNoSigningUp() throws Exception {
		mvc.perform(get("/signup")).andExpect(status().isNotFound());
		mvc.perform(post("/signup").with(csrf()).param("email", "a@example.com")).andExpect(status().isNotFound());
		mvc.perform(get("/login"))
				.andExpect(content().string(Matchers.not(Matchers.containsString("/signup"))));
	}
}
