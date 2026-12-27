package com.example.flowstate.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.Workflows;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Workflow;

@IntegrationTest
@TestPropertySource(properties = { "spring.mail.host=mail.invalid", "flowstate.mail.from=flowstate@example.com",
		"flowstate.alert.email=owner@example.com", "flowstate.public-url=https://flows.example.com/",
		"flowstate.retry-delays=10ms", "db-scheduler.polling-interval=50ms" })
class ParkedRunAlertTest {

	@Autowired
	EventIntake intake;

	@Autowired
	RunStore runs;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	JavaMailSender mail;

	@BeforeEach
	void reset() {
		await(() -> jdbc.sql("select count(*) from scheduled_tasks").query(Long.class).single() == 0);
		jdbc.sql("delete from webhook_event").update();
		when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
	}

	@Test
	void theOwnerIsToldAboutAParkedRunWithoutItsData() throws Exception {
		park("a private detail");

		var sent = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mail, timeout(10_000)).send(sent.capture());
		var run = runs.latest(1).getFirst();
		assertThat(sent.getValue().getAllRecipients()).extracting(Object::toString).containsExactly("owner@example.com");
		assertThat(sent.getValue().getSubject()).contains("orders", "needs attention");
		assertThat(sent.getValue().getContent().toString())
				.contains("https://flows.example.com/runs/" + run.id(), "step1")
				.doesNotContain("private detail");
	}

	@Test
	void aMailServerThatIsDownDoesNotDisturbTheRun() {
		doThrow(new MailSendException("down")).when(mail).send(any(MimeMessage.class));

		park("x");

		verify(mail, timeout(10_000)).send(any(MimeMessage.class));
		await(() -> jdbc.sql("select count(*) from scheduled_tasks").query(Long.class).single() == 0);
		assertThat(runs.latest(1).getFirst().status()).isEqualTo("parked");
	}

	private void park(String body) {
		// an unknown kind of step fails every time
		intake.accept(Workflows.line(1000, "orders", new Workflow.Step("no-such-step")), "evt", body.getBytes());
	}

	private static void await(java.util.function.BooleanSupplier condition) {
		var deadline = Instant.now().plus(Duration.ofSeconds(10));
		while (!condition.getAsBoolean()) {
			assertThat(Instant.now()).isBefore(deadline);
			Thread.onSpinWait();
		}
	}
}
