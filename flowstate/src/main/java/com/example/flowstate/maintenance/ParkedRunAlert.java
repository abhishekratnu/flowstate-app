package com.example.flowstate.maintenance;

import com.example.flowstate.user.CurrentUser;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import com.example.flowstate.engine.RunParked;
import com.example.flowstate.engine.RunStore;

/**
 * Emails the owner when a run is parked. Only names go into the message: what a step was sent or
 * answered may be private.
 */
@Component
class ParkedRunAlert {

	private static final Logger LOG = LoggerFactory.getLogger(ParkedRunAlert.class);

	private final RunStore runs;
	private final JavaMailSender sender;
	private final String to;
	private final String from;
	private final String publicUrl;
	private final CurrentUser user;

	ParkedRunAlert(RunStore runs, ObjectProvider<JavaMailSender> sender, @Value("${spring.mail.host:}") String host,
			@Value("${flowstate.alert.email:}") String to, @Value("${flowstate.mail.from:}") String from,
			@Value("${flowstate.public-url:}") String publicUrl, CurrentUser user) {
		this.user = user;
		this.runs = runs;
		this.sender = host.isBlank() ? null : sender.getIfAvailable();
		this.to = to.strip();
		this.from = from;
		this.publicUrl = publicUrl.strip().replaceAll("/+$", "");
		if (!this.to.isEmpty() && (this.sender == null || from.isBlank())) {
			LOG.warn("FLOWSTATE_ALERT_EMAIL is set, but email needs FLOWSTATE_SMTP_HOST and FLOWSTATE_MAIL_FROM");
		}
	}

	/** Only once the run is really parked, and outside that transaction: a slow mail server holds nothing up. */
	@TransactionalEventListener
	void on(RunParked parked) {
		if (to.isEmpty() || sender == null || from.isBlank()) {
			return;
		}
		try {
			// the alert address is the owner's: other accounts' workflows are not theirs to hear about
			if (!runs.ownerOfRun(parked.runId()).equals(Optional.of(user.ownerId()))) {
				return;
			}
			var run = runs.find(parked.runId()).orElseThrow();
			var failed = runs.steps(run.id()).stream()
					.filter(step -> step.status().equals("failed"))
					.map(RunStore.StepRun::nodeId)
					.distinct()
					.collect(Collectors.joining(", "));
			var workflow = run.workflow().replaceAll("[\\r\\n]+", " ");
			var message = sender.createMimeMessage();
			var helper = new MimeMessageHelper(message, "UTF-8");
			helper.setFrom(from);
			helper.setTo(to);
			helper.setSubject("Flowstate: " + workflow + " needs attention");
			helper.setText("""
					Run %d of "%s" stopped after its last attempt.

					Failed: %s

					See what happened and try again: %s/runs/%d
					""".formatted(run.id(), workflow, failed, publicUrl, run.id()));
			sender.send(message);
		}
		catch (Exception e) {
			// the run is parked either way, and shows in the run list
			LOG.warn("could not email about parked run {}: {}", parked.runId(), e.getMessage());
		}
	}
}
