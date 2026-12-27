package com.example.flowstate.engine.steps;

import static com.example.flowstate.engine.steps.Contexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;

class EmailStepTest {

	private static final Map<String, Object> CONFIG = Map.of("to", "{{trigger.body.to}}",
			"subject", "Hi {{trigger.body.name}}", "body", "Welcome");

	private final JavaMailSender sender = mock(JavaMailSender.class);
	private final EmailStep step = new EmailStep(sender, "flowstate@example.com");

	@Test
	void sendsOneMessage() throws Exception {
		when(sender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));

		var result = step.run(context(CONFIG, Map.of("to", "a@b.com", "name", "Ada")));

		var sent = ArgumentCaptor.forClass(MimeMessage.class);
		verify(sender).send(sent.capture());
		assertThat(sent.getValue().getAllRecipients()).extracting(Object::toString).containsExactly("a@b.com");
		assertThat(sent.getValue().getFrom()).extracting(Object::toString).containsExactly("flowstate@example.com");
		assertThat(sent.getValue().getSubject()).isEqualTo("Hi Ada");
		assertThat(result.output()).isEqualTo(Map.of("to", "a@b.com", "subject", "Hi Ada"));
	}

	@Test
	void dataCannotAddHeadersOrSendingToNonsense() {
		assertThatThrownBy(() -> step.run(context(CONFIG, Map.of("to", "a@b.com", "name", "x\r\nBcc: c@d.com"))))
				.hasMessageContaining("line break");
		assertThatThrownBy(() -> step.run(context(CONFIG, Map.of("to", "not an address", "name", "x"))))
				.isInstanceOf(Exception.class);
		verify(sender, never()).send(any(MimeMessage.class));
	}

	@Test
	void withoutAMailServerAWorkflowUsingEmailIsRefused() {
		assertThatThrownBy(() -> new EmailStep(null, "").validate(CONFIG)).hasMessageContaining("FLOWSTATE_SMTP_HOST");
	}
}
