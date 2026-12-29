package com.example.flowstate.webhook;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.connector.Connector;
import com.example.flowstate.waiting.Waits;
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
	private final Waits waits;

	WebhookController(WorkflowStore workflows, EventIntake intake, Samples samples, List<Connector> connectors,
			Environment environment, Waits waits) {
		this.waits = waits;
		this.workflows = workflows;
		this.intake = intake;
		this.samples = samples;
		this.connectors = connectors.stream().collect(Collectors.toMap(Connector::id, Function.identity()));
		this.environment = environment;
	}

	// Takes the request itself so nothing reads or converts the body before it is verified.
	@PostMapping("/hooks/{hookId}")
	ResponseEntity<?> receive(@PathVariable String hookId, HttpServletRequest request) throws IOException {
		var workflow = workflows.findByHookId(hookId).filter(found -> found.trigger().isWebhook()).orElse(null);
		if (workflow != null) {
			// an app can check the address of a workflow that is off, but its events are not taken
			var open = workflow.enabled() || samples.isListening(workflow.id());
			return accept(request, workflow.connector(), workflow.secretEnv(), "workflow '" + workflow.name() + "'",
					open, (eventId, body) -> {
						if (workflow.enabled()) {
							intake.accept(workflow, eventId, body);
						}
						// for a workflow that is off, this is all that happens to the event
						samples.capture(workflow.id(), body);
					});
		}
		var wait = waits.hook(hookId).orElse(null);
		if (wait != null) {
			return accept(request, wait.connector(), wait.secretEnv(), "a wait step", true,
					(eventId, body) -> waits.receive(hookId, eventId, body));
		}
		return status(HttpStatus.NOT_FOUND);
	}

	/**
	 * The same rules for every address: size first, then the signature over the raw bytes.
	 *
	 * @param open whether events are taken; if not, the address says nothing of itself except to a handshake
	 */
	private ResponseEntity<?> accept(HttpServletRequest request, String connectorId, String secretEnv,
			String owner, boolean open, BiConsumer<String, byte[]> store) throws IOException {
		if (request.getContentLengthLong() > MAX_BODY_BYTES) {
			return status(open ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.NOT_FOUND);
		}
		// one byte over the cap is enough to know, whatever Content-Length claimed or omitted
		var body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
		if (body.length > MAX_BODY_BYTES) {
			return status(open ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.NOT_FOUND);
		}
		var connector = connectors.get(connectorId);
		var secret = environment.getProperty(secretEnv);
		if (connector == null || secret == null || secret.isBlank()) {
			if (!open) {
				return status(HttpStatus.NOT_FOUND);
			}
			// the sender should try again once the server is put right
			LOG.error("{}: its connector or the variable {} is missing", owner, secretEnv);
			return status(HttpStatus.SERVICE_UNAVAILABLE);
		}
		var eventId = connector.webhookVerifier().verify(request::getHeader, body, secret).orElse(null);
		if (eventId == null) {
			return status(open ? HttpStatus.UNAUTHORIZED : HttpStatus.NOT_FOUND);
		}
		var reply = connector.webhookVerifier().handshake(body).orElse(null);
		if (reply != null) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(reply);
		}
		if (!open) {
			return status(HttpStatus.NOT_FOUND);
		}
		store.accept(eventId, body);
		return status(HttpStatus.ACCEPTED);
	}

	private static ResponseEntity<Void> status(HttpStatus status) {
		return ResponseEntity.status(status).build();
	}
}
