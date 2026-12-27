package com.example.flowstate.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.flowstate.IntegrationTest;

/** A mail server that is down must not make the app look down. */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(properties = { "spring.mail.host=nowhere.invalid" })
class HealthTest {

	@Autowired
	MockMvc mvc;

	@Test
	void healthIsOpenAndSaysNothingMore() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(status().isOk())
				.andExpect(content().json("{\"status\":\"UP\"}", org.springframework.test.json.JsonCompareMode.STRICT));
	}

	@Test
	void nothingElseOfItIsThere() throws Exception {
		for (var path : new String[] { "/actuator", "/actuator/env", "/actuator/health/db" }) {
			mvc.perform(get(path)).andExpect(status().is3xxRedirection());
		}
	}
}
