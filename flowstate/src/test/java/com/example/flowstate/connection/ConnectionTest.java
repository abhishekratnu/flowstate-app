package com.example.flowstate.connection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import com.example.flowstate.IntegrationTest;

/** An {@link IntegrationTest} with the mock app and a key to encrypt with. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@IntegrationTest
@Import(MockApp.class)
@TestPropertySource(properties = { "FLOWSTATE_ENCRYPTION_KEY=dGVzdC1vbmx5LWVuY3J5cHRpb24ta2V5LTMyLWJ5dGU=",
		"FLOWSTATE_OAUTH_MOCK_CLIENT_ID=" + MockProvider.CLIENT_ID,
		"FLOWSTATE_OAUTH_MOCK_CLIENT_SECRET=" + MockProvider.CLIENT_SECRET,
		"flowstate.retry-delays=10ms,10ms", "db-scheduler.polling-interval=50ms" })
public @interface ConnectionTest {
}
