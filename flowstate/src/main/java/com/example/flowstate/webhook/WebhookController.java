package com.example.flowstate.webhook;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.workflow.WorkflowStore;

/** Never runs steps: it verifies, stores, queues and answers. */
@RestController
class WebhookController {

	static final int MAX_BODY_BYTES = 1024 * 1024;

	private static final Logger LOG = LoggerFactory.getLogger(WebhookController.class);

	private final WorkflowStore workflows;
	private final EventIntake intake;
	private final Samples samples;
	private final Map<String, Connector> connectors;
	private final Environment environment;

	WebhookController(WorkflowStore workflows, EventIntake intake, Samples samples, List<Connector> connectors,
			Environment environment) {
		this.workflows = workflows;
		this.intake = intake;
		this.samples = samples;
		this.connectors = connectors.stream().collect(Collectors.toMap(Connector::id, Function.identity()));
		this.environment = environment;
	}

	// Takes the request itself so nothing reads or converts the body before it is verified.
	@PostMapping("/hooks/{hookId}")
	ResponseEntity<Void> receive(@PathVariable String hookId, HttpServletRequest request) throws IOException {
		var workflow = workflows.findByHookId(hookId)
				.filter(found -> found.trigger().isWebhook())
				.filter(found -> found.enabled() || samples.isListening(found.id()))
				.orElse(null);
		if (workflow == null) {
			return status(HttpStatus.NOT_FOUND);
		}
		if (request.getContentLengthLong() > MAX_BODY_BYTES) {
			return status(HttpStatus.CONTENT_TOO_LARGE);
		}
		// one byte over the cap is enough to know, whatever Content-Length claimed or omitted
		var body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
		if (body.length > MAX_BODY_BYTES) {
			return status(HttpStatus.CONTENT_TOO_LARGE);
		}
		var connector = connectors.get(workflow.connector());
		var secret = environment.getProperty(workflow.secretEnv());
		if (connector == null || secret == null || secret.isBlank()) {
			// the sender should try again once the server is put right
			LOG.error("workflow '{}': its connector or the variable {} is missing", workflow.name(), workflow.secretEnv());
			return status(HttpStatus.SERVICE_UNAVAILABLE);
		}
		var eventId = connector.webhookVerifier().verify(request::getHeader, body, secret).orElse(null);
		if (eventId == null) {
			return status(HttpStatus.UNAUTHORIZED);
		}
		if (workflow.enabled()) {
			intake.accept(workflow, eventId, body);
		}
		// for a workflow that is off, this is all that happens to the event
		samples.capture(workflow.id(), body);
		return status(HttpStatus.ACCEPTED);
	}

	private static ResponseEntity<Void> status(HttpStatus status) {
		return ResponseEntity.status(status).build();
	}
}
