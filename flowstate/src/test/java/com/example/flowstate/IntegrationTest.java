package com.example.flowstate;

import org.junit.jupiter.api.extension.ExtendWith;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** The whole application on a random port, against a real Postgres. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"flowstate.owner.username=" + IntegrationTest.USERNAME,
		// bcrypt of IntegrationTest.PASSWORD, for tests only
		"flowstate.owner.password-hash=" + IntegrationTest.PASSWORD_HASH })
@Import(TestDatabase.class)
@ExtendWith(AsOwner.class)
public @interface IntegrationTest {

	String USERNAME = "owner";
	String PASSWORD = "correct-horse-battery";
	String PASSWORD_HASH = "$2y$10$aE4D447mZExT3eyQYCB/z.dVxGfLh1g2K.T51SEEScfyL0qdcz2BC";
}
