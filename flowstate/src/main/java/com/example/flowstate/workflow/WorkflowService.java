package com.example.flowstate.workflow;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.flowstate.limits.Limits;

/**
 * Changes to workflows. One that is switched on is only saved if the validator finds no problem; one
 * that is off may be saved unfinished.
 */
@Service
public class WorkflowService {

	/** A problem and the workflow it was found in. */
	public record Error(String workflow, String node, String message) {
	}

	public static class Invalid extends RuntimeException {
		private final transient List<Error> errors;

		public Invalid(List<Error> errors) {
			super(errors.stream()
					.map(e -> "workflow '" + e.workflow() + "': " + (e.node() == null ? "" : e.node() + ": ") + e.message())
					.reduce((a, b) -> a + "; " + b)
					.orElse("invalid"));
			this.errors = errors;
		}

		public List<Error> errors() {
			return errors;
		}
	}

	/** The change clashes with what is stored. */
	public static class Conflict extends RuntimeException {
		Conflict(String message) {
			super(message);
		}
	}

	public static class NotFound extends RuntimeException {
		NotFound() {
			super("no such workflow");
		}
	}

	private static final Pattern ADDRESS = Pattern.compile("[0-9a-f]{64}");
	private static final Pattern HOOK_ID = Pattern.compile("[A-Za-z0-9_-]{32,128}");

	private final WorkflowStore store;
	private final Validator validator;
	private final Schedules schedules;
	private final Limits limits;
	private final SecureRandom random = new SecureRandom();

	WorkflowService(WorkflowStore store, Validator validator, Schedules schedules, Limits limits) {
		this.limits = limits;
		this.schedules = schedules;
		this.store = store;
		this.validator = validator;
	}

	/** A new workflow starts switched off, with a hook ID nobody can guess. */
	@Transactional
	public Workflow create(WorkflowDraft draft) {
		var definition = checkedAsDraft(draft);
		requireExists(draft);
		return insert(addressed(definition, null), newHookId(), false);
	}

	@Transactional
	public Workflow update(long id, int fromVersion, WorkflowDraft draft) {
		var existing = locked(id);
		var definition = addressed(existing.enabled() ? checked(draft) : checkedAsDraft(draft), existing);
		if (draft.onFailure() != null) {
			if (draft.onFailure() == id) {
				throw invalid(draft.name(), "a workflow cannot be its own failure workflow");
			}
			requireExists(draft);
		}
		try {
			if (!store.update(id, fromVersion, definition)) {
				throw new Conflict("the workflow has changed since version " + fromVersion);
			}
		}
		catch (DuplicateKeyException e) {
			throw new Conflict("another workflow is already called " + draft.name());
		}
		return scheduled(get(id));
	}

	/** Switching on checks again: the environment may have changed since the last save. */
	@Transactional
	public Workflow setEnabled(long id, boolean enabled) {
		var workflow = locked(id);
		if (enabled) {
			checked(WorkflowDraft.of(workflow));
			if (workflow.trigger().isApp() && !store.hasInstallation(workflow.connector())) {
				throw invalid(workflow.name(), "connect your " + workflow.connector() + " account first, under Connections");
			}
		}
		store.setEnabled(id, enabled);
		return scheduled(get(id));
	}

	/** For a test run: it may be switched off, but must be free of problems. */
	public Workflow getRunnable(long id) {
		var workflow = get(id);
		checked(WorkflowDraft.of(workflow));
		return workflow;
	}

	/** Run history stays: each run has its own copy of the graph. */
	@Transactional
	public void delete(long id) {
		store.forgetFailureWorkflow(id);
		if (!store.delete(id)) {
			throw new NotFound();
		}
	}

	/**
	 * Creates each workflow, or saves a new version of the one with the same name. All or none. Whether
	 * an existing one is switched on is left alone unless the file says.
	 */
	@Transactional
	public List<Workflow> importAll(List<WorkflowFile.Entry> entries) {
		var errors = new ArrayList<Error>();
		entries.forEach(entry -> errors.addAll(errorsIn(entry.toDraft(), problem -> true)));
		if (!errors.isEmpty()) {
			throw new Invalid(errors);
		}
		var saved = entries.stream().map(entry -> {
			var existing = store.findByName(entry.name()).orElse(null);
			if (existing == null) {
				return insert(addressed(checked(entry.toDraft()), null), hookIdOf(entry),
						Boolean.TRUE.equals(entry.enabled()));
			}
			if (entry.hookId() != null && !entry.hookId().equals(existing.hookId())) {
				throw invalid(entry.name(), "hook-id cannot be changed");
			}
			// what it does on failure is set below, once every workflow in the file exists
			var draft = entry.toDraft();
			var updated = update(existing.id(), existing.version(), new WorkflowDraft(draft.name(), draft.connector(),
					draft.secretEnv(), draft.nodes(), draft.edges(), existing.onFailure(), draft.trigger()));
			return entry.enabled() == null ? updated : setEnabled(updated.id(), entry.enabled());
		}).toList();
		entries.forEach(this::linkFailureWorkflow);
		return saved.stream().map(workflow -> get(workflow.id())).toList();
	}

	/** For the file named at startup: takes in each workflow the first time its name is seen. */
	@Transactional
	List<String> importNew(List<WorkflowFile.Entry> entries) {
		var imported = new ArrayList<String>();
		for (var entry : entries) {
			if (!store.markImported(entry.name()) || store.findByName(entry.name()).isPresent()) {
				continue;
			}
			var workflow = insert(addressed(checked(entry.toDraft()), null), hookIdOf(entry), !Boolean.FALSE.equals(entry.enabled()));
			store.adoptEvents(workflow.id(), workflow.name());
			imported.add(workflow.name());
		}
		entries.stream().filter(entry -> imported.contains(entry.name())).forEach(this::linkFailureWorkflow);
		return imported;
	}

	/**
	 * Gives every wait step an address of its own, which senders keep: one that was given is left if no
	 * one else has it, and one that was left out is taken from the version before.
	 *
	 * @param before the workflow being changed, or null for a new one
	 */
	private WorkflowStore.Definition addressed(WorkflowStore.Definition definition, Workflow before) {
		var taken = new HashSet<String>();
		var nodes = definition.graph().nodes().stream().map(node -> {
			if (!"wait".equals(node.type())) {
				return node;
			}
			var address = node.config().get("address") instanceof String given ? given : previousAddress(before, node);
			if (address == null || !ADDRESS.matcher(address).matches() || !taken.add(address)
					|| store.addressUsedElsewhere(address, before == null ? 0 : before.id())) {
				address = newHookId();
				taken.add(address);
			}
			var config = new LinkedHashMap<>(node.config());
			config.put("address", address);
			return new Graph.Node(node.id(), node.type(), config, node.position());
		}).toList();
		return new WorkflowStore.Definition(definition.name(), definition.connector(), definition.secretEnv(),
				new Graph(nodes, definition.graph().edges()), definition.onFailure(), definition.trigger());
	}

	private static String previousAddress(Workflow before, Graph.Node node) {
		return before == null ? null : before.graph().nodes().stream()
				.filter(old -> old.id().equals(node.id()) && "wait".equals(old.type()))
				.map(old -> (String) old.config().get("address"))
				.filter(Objects::nonNull)
				.findFirst()
				.orElse(null);
	}

	private void linkFailureWorkflow(WorkflowFile.Entry entry) {
		if (entry.onFailure() == null) {
			return;
		}
		var workflow = store.findByName(entry.name()).orElseThrow(NotFound::new);
		var target = store.findByName(entry.onFailure())
				.orElseThrow(() -> invalid(entry.name(), "on-failure names no workflow: " + entry.onFailure()));
		if (target.id() == workflow.id()) {
			throw invalid(entry.name(), "a workflow cannot be its own failure workflow");
		}
		if (!Objects.equals(workflow.onFailure(), target.id())) {
			store.update(workflow.id(), workflow.version(), new WorkflowStore.Definition(workflow.name(),
					workflow.connector(), workflow.secretEnv(), workflow.graph(), target.id(), workflow.trigger()));
		}
	}

	private void requireExists(WorkflowDraft draft) {
		if (draft.onFailure() != null && store.find(draft.onFailure().longValue()).isEmpty()) {
			throw invalid(draft.name(), "the failure workflow no longer exists");
		}
	}

	public Workflow get(long id) {
		return store.find(id).orElseThrow(NotFound::new);
	}

	/** Nobody else can change or switch it until the transaction ends. */
	private Workflow locked(long id) {
		return store.lock(id).orElseThrow(NotFound::new);
	}

	private Workflow insert(WorkflowStore.Definition definition, String hookId, boolean enabled) {
		limits.requireRoomForWorkflow();
		try {
			return scheduled(get(store.insert(hookId, enabled, definition)));
		}
		catch (DuplicateKeyException e) {
			// the message must not repeat the hook ID
			throw new Conflict("the name or hook-id of '" + definition.name() + "' is already used by another workflow");
		}
	}

	/** Every change to a workflow goes through here, so that its next time to run follows. */
	private Workflow scheduled(Workflow workflow) {
		schedules.follow(workflow);
		return workflow;
	}

	private String hookIdOf(WorkflowFile.Entry entry) {
		if (entry.hookId() == null) {
			return newHookId();
		}
		if (!HOOK_ID.matcher(entry.hookId()).matches()) {
			throw invalid(entry.name(), "hook-id must be 32 to 128 letters, digits, '-' or '_'");
		}
		return entry.hookId();
	}

	private String newHookId() {
		var bytes = new byte[32];
		random.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private WorkflowStore.Definition checked(WorkflowDraft draft) {
		return definition(draft, errorsIn(draft, problem -> true));
	}

	/** Refuses only what cannot be stored at all. */
	private WorkflowStore.Definition checkedAsDraft(WorkflowDraft draft) {
		return definition(draft, errorsIn(draft, Validator.Problem::blocksSaving));
	}

	private static WorkflowStore.Definition definition(WorkflowDraft draft, List<Error> errors) {
		if (!errors.isEmpty()) {
			throw new Invalid(errors);
		}
		return new WorkflowStore.Definition(draft.name(), draft.connector(), draft.secretEnv(),
				new Graph(draft.nodes(), draft.edges()), draft.onFailure(), draft.trigger());
	}

	private List<Error> errorsIn(WorkflowDraft draft, Predicate<Validator.Problem> which) {
		return validator.check(draft).stream()
				.filter(which)
				.map(problem -> new Error(draft.name(), problem.node(), problem.message()))
				.toList();
	}

	private static Invalid invalid(String workflow, String message) {
		return new Invalid(List.of(new Error(workflow, null, message)));
	}
}
