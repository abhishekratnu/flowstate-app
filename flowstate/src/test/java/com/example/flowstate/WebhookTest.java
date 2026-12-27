package com.example.flowstate;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.test.context.TestPropertySource;

/** An {@link IntegrationTest} with the two test workflows loaded. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@IntegrationTest
@TestPropertySource(properties = { "flowstate.workflows-file=src/test/resources/workflows-test.yaml",
		"TEST_SECRET_FIRST=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=",
		"TEST_SECRET_SECOND=whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItdHdvISE=" })
public @interface WebhookTest {
}
