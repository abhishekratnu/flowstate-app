package com.example.flowstate.engine.steps;

import java.util.List;
import java.util.Map;

import jakarta.mail.internet.InternetAddress;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;
import com.example.flowstate.limits.Limits;

/** Sends a plain-text email through the configured SMTP server. */
@Component
public class EmailStep implements Step {

	private final JavaMailSender sender;
	private final String from;
	/** Null where there is only the owner. */
	private final Limits limits;

	@Autowired
	EmailStep(ObjectProvider<JavaMailSender> sender, @Value("${spring.mail.host:}") String host,
			@Value("${flowstate.mail.from:}") String from, Limits limits) {
		this(host.isBlank() ? null : sender.getIfAvailable(), from, limits);
	}

	EmailStep(JavaMailSender sender, String from) {
		this(sender, from, null);
	}

	private EmailStep(JavaMailSender sender, String from, Limits limits) {
		this.limits = limits;
		this.sender = sender;
		this.from = from;
	}

	@Override
	public String type() {
		return "email";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("Email", "Send a plain-text email", List.of(
				Field.of("to", "To", Kind.TEXT, true, "Separate several addresses with commas.",
						"owner@example.com"),
				Field.of("subject", "Subject", Kind.TEXT, true, "", ""),
				Field.of("body", "Message", Kind.LONG_TEXT, true, "", "")), false);
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "to", "subject", "body");
		Settings.require(config, "to", "subject", "body");
		if (sender == null || from.isBlank()) {
			throw new IllegalArgumentException("email needs FLOWSTATE_SMTP_HOST and FLOWSTATE_MAIL_FROM to be set");
		}
	}

	@Override
	public StepResult run(StepContext context) throws Exception {
		validate(context.config());
		var to = header(context, "to");
		var subject = header(context, "subject");
		var body = Template.asText(Template.renderTree(context.config().get("body"), context.data()));
		var message = sender.createMimeMessage();
		var helper = new MimeMessageHelper(message, "UTF-8");
		helper.setFrom(from);
		var recipients = InternetAddress.parse(to, true);
		for (var recipient : recipients) {
			recipient.validate();
		}
		helper.setTo(recipients);
		helper.setSubject(subject);
		helper.setText(body);
		if (limits != null) {
			limits.requireMayEmail(java.util.Arrays.stream(recipients).map(InternetAddress::getAddress).toList());
		}
		sender.send(message);
		if (limits != null) {
			limits.emailSent();
		}
		return StepResult.of(Map.of("to", to, "subject", subject));
	}

	private static String header(StepContext context, String name) {
		var value = Template.asText(Template.renderTree(context.config().get(name), context.data()));
		if (value.contains("\r") || value.contains("\n")) {
			throw new IllegalArgumentException("'" + name + "' must not contain a line break");
		}
		return value;
	}
}
