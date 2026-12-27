package com.example.flowstate.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Templates;
import com.example.flowstate.workflow.Trigger;
import com.example.flowstate.workflow.Validator;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowFile;
import com.example.flowstate.workflow.WorkflowService;
import com.example.flowstate.workflow.WorkflowStore;

/** Behind the owner's login and CSRF protection. */
@RestController
@RequestMapping("/api")
class WorkflowController {

	record Summary(long id, String name, boolean enabled, int version, String hookPath, String startedBy) {
		static Summary of(Workflow w) {
			return new Summary(w.id(), w.name(), w.enabled(), w.version(), "/hooks/" + w.hookId(),
					w.trigger().type());
		}
	}

	/** @param problems what has to be put right before it can be switched on */
	record Detail(long id, String name, boolean enabled, int version, String hookPath, String connector,
			String secretEnv, List<Graph.Node> nodes, List<Graph.Edge> edges, Long onFailure, Trigger trigger,
			List<Validator.Problem> problems) {
	}

	/** The draft, and for a change the version it was made from. */
	record Save(Integer version, String name, String connector, String secretEnv, List<Graph.Node> nodes,
			List<Graph.Edge> edges, Long onFailure, Trigger trigger) {
		WorkflowDraft draft() {
			return new WorkflowDraft(name, connector, secretEnv, nodes, edges, onFailure, trigger);
		}
	}

	private final WorkflowService service;
	private final WorkflowStore store;
	private final Validator validator;
	private final Templates templates;

	WorkflowController(WorkflowService service, WorkflowStore store, Validator validator, Templates templates) {
		this.templates = templates;
		this.service = service;
		this.store = store;
		this.validator = validator;
	}

	private Detail detail(Workflow w) {
		return new Detail(w.id(), w.name(), w.enabled(), w.version(), "/hooks/" + w.hookId(), w.connector(),
				w.secretEnv(), w.graph().nodes(), w.graph().edges(), w.onFailure(),
				w.trigger(), validator.check(WorkflowDraft.of(w)));
	}

	private String nameOf(long id) {
		return store.find(id).map(Workflow::name).orElse(null);
	}

	record Use(String name, String connector, String secretEnv, Map<String, String> values) {
	}

	@GetMapping("/templates")
	List<Templates.Template> templates() {
		return templates.all();
	}

	/** A new workflow from a template, switched off like any other new one. */
	@PostMapping(path = "/templates/{id}", consumes = "application/json")
	@ResponseStatus(HttpStatus.CREATED)
	Detail use(@PathVariable String id, @RequestBody String body) {
		var use = ApiErrors.STRICT.readValue(body, Use.class);
		var draft = templates.draft(id, use.name(), use.connector(), use.secretEnv(), use.values())
				.orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));
		return detail(service.create(draft));
	}

	/** A script or page sends this token back in the named header with every change. */
	@GetMapping("/csrf")
	Map<String, String> csrf(CsrfToken token) {
		return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
	}

	@GetMapping("/workflows")
	List<Summary> list() {
		return store.all().stream().map(Summary::of).toList();
	}

	@PostMapping(path = "/workflows", consumes = "application/json")
	@ResponseStatus(HttpStatus.CREATED)
	Detail create(@RequestBody String body) {
		return detail(service.create(ApiErrors.STRICT.readValue(body, Save.class).draft()));
	}

	@GetMapping("/workflows/{id}")
	Detail get(@PathVariable long id) {
		return detail(service.get(id));
	}

	@PutMapping(path = "/workflows/{id}", consumes = "application/json")
	Detail update(@PathVariable long id, @RequestBody String body) {
		var save = ApiErrors.STRICT.readValue(body, Save.class);
		if (save.version() == null) {
			throw new IllegalArgumentException("'version' must say which version was changed");
		}
		return detail(service.update(id, save.version(), save.draft()));
	}

	@DeleteMapping("/workflows/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable long id) {
		service.delete(id);
	}

	@PostMapping("/workflows/{id}/enable")
	Detail enable(@PathVariable long id) {
		return detail(service.setEnabled(id, true));
	}

	@PostMapping("/workflows/{id}/disable")
	Detail disable(@PathVariable long id) {
		return detail(service.setEnabled(id, false));
	}

	@GetMapping("/workflows/{id}/versions")
	List<WorkflowStore.Version> versions(@PathVariable long id) {
		service.get(id);
		return store.versions(id);
	}

	@GetMapping("/workflows/{id}/versions/{version}")
	Detail version(@PathVariable long id, @PathVariable int version) {
		return store.findVersion(id, version).map(this::detail)
				.orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	@GetMapping(path = "/workflows/export", produces = "application/yaml")
	String exportAll() {
		return WorkflowFile.write(store.all(), this::nameOf);
	}

	@GetMapping(path = "/workflows/{id}/export", produces = "application/yaml")
	String export(@PathVariable long id) {
		return WorkflowFile.write(List.of(service.get(id)), this::nameOf);
	}

	@PostMapping(path = "/workflows/import", consumes = { "application/yaml", "text/plain" })
	List<Summary> importFile(@RequestBody String yaml) {
		return service.importAll(WorkflowFile.read(yaml)).stream().map(Summary::of).toList();
	}
}
