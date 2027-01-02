package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LegalConfigTest {

	@Test
	void signUpCannotOpenWithoutSayingWhoRunsIt() {
		assertThatThrownBy(() -> new LegalPages("", "help@example.com", java.time.Duration.ofDays(30)).requireFilledIn())
				.hasMessageContaining("FLOWSTATE_OPERATOR_NAME");
		assertThatThrownBy(() -> new LegalPages("Someone", " ", java.time.Duration.ofDays(30)).requireFilledIn())
				.hasMessageContaining("FLOWSTATE_CONTACT_EMAIL");
	}
}
