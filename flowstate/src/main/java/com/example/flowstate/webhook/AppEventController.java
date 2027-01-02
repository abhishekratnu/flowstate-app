package com.example.flowstate.webhook;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.installation.InstallationStore;
import com.example.flowstate.limits.LimitReached;
import com.example.flowstate.workflow.WorkflowStore;

/**
 * The one address an installed app sends everything to. An event goes to the workflows of whoever connected
 * that installation, and to nobody else's.
 */
@RestController
class AppEventController {

	private static final Logger LOG = LoggerFactory.getLogger(AppEventController.class);

	private final Map<String, Connector> connectors;
	private final InstallationStore installations;
	private final WorkflowStore workflows;
	private final EventIntake intake;
	private final Samples samples;
	private final TransactionTemplate transaction;

	AppEventController(List<Connector> connectors, InstallationStore installations, WorkflowStore workflows,
			EventIntake intake, Samples samples, TransactionTemplate transaction) {
		this.connectors = connectors.stream().collect(Collectors.toMap(Connector::id, Function.identity()));
		this.installations = installations;
		this.workflows = workflows;
		this.intake = intake;
		this.samples = samples;
		this.transaction = transaction;
	}

	@PostMapping("/hooks/app/{app}")
	ResponseEntity<?> receive(@PathVariable String app, HttpServletRequest request) throws IOException {
		var events = connectors.containsKey(app) ? connectors.get(app).appEvents().orElse(null) : null;
		if (events == null || !events.missing().isEmpty()) {
			return status(HttpStatus.NOT_FOUND);
		}
		var body = request.getInputStream().readNBytes(WebhookController.MAX_BODY_BYTES + 1);
		if (body.length > WebhookController.MAX_BODY_BYTES) {
			return status(HttpStatus.CONTENT_TOO_LARGE);
		}
		var delivery = events.verify(request::getHeader, body).orElse(null);
		if (delivery == null) {
			return status(HttpStatus.UNAUTHORIZED);
		}
		var reply = events.handshake(body).orElse(null);
		if (reply != null) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(reply);
		}
		if (delivery.installation() != null) {
			// every workflow it starts is saved and queued, or none is and the app sends it again
			transaction.executeWithoutResult(status -> take(app, delivery, body));
		}
		return status(HttpStatus.ACCEPTED);
	}

	private void take(String app, AppEvents.Delivery delivery, byte[] body) {
		var installation = delivery.installation();
		switch (delivery.change()) {
			case REMOVED -> installations.remove(app, installation);
			case SUSPENDED -> installations.suspend(app, installation, true);
			case RESTORED -> installations.suspend(app, installation, false);
			case NONE -> {
			}
		}
		if (delivery.kind() == null) {
			return;
		}
		for (var owner : installations.owners(app, installation)) {
			for (var workflow : workflows.startedByApp(app, owner)) {
				if (!workflow.trigger().wants(delivery.kind())) {
					continue;
				}
				if (workflow.enabled()) {
					try {
						intake.accept(workflow, delivery.eventId(), body, delivery.kind());
					}
					catch (LimitReached e) {
						// the others still get it
						LOG.warn("workflow '{}': {}", workflow.name(), e.getMessage());
						continue;
					}
				}
				samples.capture(workflow.id(), body, delivery.kind());
			}
		}
	}

	private static ResponseEntity<Void> status(HttpStatus status) {
		return ResponseEntity.status(status).build();
	}
}
