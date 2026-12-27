package com.example.flowstate.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.example.flowstate.connection.Connections;
import com.example.flowstate.workflow.WorkflowStore;

/** The owner's accounts at other apps. Keys and tokens go in, and never come out. */
@RestController
@RequestMapping("/api/connections")
class ConnectionController {

	/** @param callback the address to register with the app, for one connected by signing in; otherwise null */
	record App(String id, String label, String kind, List<String> hosts, List<String> missing, String callback) {
	}

	/** @param usedBy names of the workflows with a step that uses it */
	record Entry(long id, String app, String name, String status, List<String> hosts, String header, Instant createdAt,
			List<String> usedBy) {
	}

	/** @param ready whether the server has a key to encrypt with */
	record Overview(boolean ready, List<App> apps, List<Entry> connections) {
	}

	record NewKey(String app, String name, String key, List<String> hosts, String header, String prefix) {
	}

	record Key(String key) {
	}

	/** Either an app and a name for a new connection, or the ID of one to reconnect. */
	record Authorize(String app, String name, Long id) {
	}

	private final Connections connections;
	private final WorkflowStore workflows;

	ConnectionController(Connections connections, WorkflowStore workflows) {
		this.connections = connections;
		this.workflows = workflows;
	}

	@GetMapping
	Overview all() {
		var apps = connections.apps().stream()
				.map(app -> new App(app.id(), app.label(), app.kind(), app.hosts(), app.missing(),
						app.kind().equals("oauth2") ? callback(app.id()) : null))
				.toList();
		return new Overview(connections.isReady(), apps, connections.all().stream().map(this::entry).toList());
	}

	@PostMapping(consumes = "application/json")
	@ResponseStatus(HttpStatus.CREATED)
	Entry addKey(@RequestBody String body) {
		var asked = ApiErrors.STRICT.readValue(body, NewKey.class);
		return entry(connections.addKey(asked.app(), asked.name(), asked.key(), asked.hosts(), asked.header(),
				asked.prefix()));
	}

	@PutMapping(path = "/{id}/key", consumes = "application/json")
	Entry replaceKey(@PathVariable long id, @RequestBody String body) {
		return connections.replaceKey(id, ApiErrors.STRICT.readValue(body, Key.class).key()).map(this::entry)
				.orElseThrow(ConnectionController::notFound);
	}

	/** Gives the address of the app's own page, where the owner agrees. */
	@PostMapping(path = "/authorize", consumes = "application/json")
	Map<String, String> authorize(@RequestBody String body) {
		var asked = ApiErrors.STRICT.readValue(body, Authorize.class);
		var url = asked.id() == null ? connections.start(asked.app(), asked.name(), callback(asked.app()))
				: connections.restart(asked.id(), ConnectionController::callback)
						.orElseThrow(ConnectionController::notFound);
		return Map.of("url", url);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable long id) {
		if (!connections.delete(id)) {
			throw notFound();
		}
	}

	private Entry entry(Connections.View view) {
		var usedBy = workflows.all().stream()
				.filter(workflow -> workflow.graph().nodes().stream()
						.anyMatch(node -> view.name().equals(node.config().get("connection"))))
				.map(workflow -> workflow.name())
				.toList();
		return new Entry(view.id(), view.app(), view.name(), view.status(), view.hosts(), view.header(),
				view.createdAt(), usedBy);
	}

	/** As the owner's browser reaches this server. Kept until the browser is back, as it must not change. */
	private static String callback(String app) {
		return ServletUriComponentsBuilder.fromCurrentContextPath().path("/oauth/callback/{app}")
				.buildAndExpand(String.valueOf(app)).encode().toUriString();
	}

	private static ResponseStatusException notFound() {
		return new ResponseStatusException(HttpStatus.NOT_FOUND);
	}
}
