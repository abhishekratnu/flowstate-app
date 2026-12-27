package com.example.flowstate;

import org.springframework.boot.SpringApplication;

import com.example.flowstate.connection.MockApp;
import com.example.flowstate.connection.MockProvider;

/**
 * The app with a mock provider to connect to, on a throwaway database: {@code ./mvnw spring-boot:test-run}.
 * Log in with the name and password in {@link IntegrationTest}.
 */
public class TryWithMockApp {

	public static void main(String[] args) {
		System.setProperty("server.port", "8090");
		System.setProperty("mock.port", "8091");
		System.setProperty("flowstate.owner.username", IntegrationTest.USERNAME);
		System.setProperty("flowstate.owner.password-hash", IntegrationTest.PASSWORD_HASH);
		// for this throwaway database only
		System.setProperty("FLOWSTATE_ENCRYPTION_KEY", "dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=");
		System.setProperty("FLOWSTATE_OAUTH_MOCK_CLIENT_ID", MockProvider.CLIENT_ID);
		System.setProperty("FLOWSTATE_OAUTH_MOCK_CLIENT_SECRET", MockProvider.CLIENT_SECRET);
		SpringApplication.from(FlowstateApplication::main).with(TestDatabase.class, MockApp.class).run(args);
	}
}
