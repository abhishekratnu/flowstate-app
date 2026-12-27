package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.example.flowstate.IntegrationTest;

class OwnerConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(OwnerConfig.class);

	@Test
	void startsWithUsernameAndBcryptHash() {
		runner.withPropertyValues("flowstate.owner.username=owner",
				"flowstate.owner.password-hash=" + IntegrationTest.PASSWORD_HASH)
				.run(context -> assertThat(context).hasNotFailed());
	}

	@ParameterizedTest
	@CsvSource({ "'', ''", "owner, ''", "owner, plain-text-password", "owner, $2y$10$tooshort" })
	void refusesToStartWithoutAUsableLogin(String username, String hash) {
		runner.withPropertyValues("flowstate.owner.username=" + username, "flowstate.owner.password-hash=" + hash)
				.run(context -> assertThat(context).getFailure()
						.rootCause().hasMessageContaining("FLOWSTATE_OWNER_"));
	}

	@Test
	void failureMessageDoesNotEchoTheConfiguredValue() {
		runner.withPropertyValues("flowstate.owner.username=owner",
				"flowstate.owner.password-hash=my-real-password")
				.run(context -> assertThat(context).getFailure()
						.rootCause().message().doesNotContain("my-real-password"));
	}
}
