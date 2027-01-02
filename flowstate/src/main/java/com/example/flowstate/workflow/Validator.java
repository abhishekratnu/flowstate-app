package com.example.flowstate.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import com.example.flowstate.secret.UserSecrets;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.engine.Step;
import com.example.flowstate.expression.Template;
import com.fasterxml.jackson.annotation.JsonIgnore;

/** Everything that can be known to be wrong with a workflow before an event arrives. */
@Component
public class Validator {

	/**
	 * @param node the ID of the node at fault, or null for the workflow as a whole
	 * @param blocksSaving whether not even an unfinished workflow can be stored like this
	 */
	public record Problem(String node, String message, @JsonIgnore boolean blocksSaving) {
	}

	/** Only variables named like this can be read by an expression. */
	public static final String SECRET_PREFIX = "FLOWSTATE_SECRET_";

	private static final Pattern STEP_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
	private static final int MAX_NAME = 100;
	private static final int MAX_NODES = 200;

	private final Map<String, Connector> connectors;
	private final Map<String, Step> steps;
	private final UnaryOperator<String> environment;

	@Autowired
	Validator(List<Connector> connectors, List<Step> steps, UserSecrets secrets) {
		this(connectors, steps, secrets::variable);
	}

	Validator(List<Connector> connectors, List<Step> steps, UnaryOperator<String> environment) {
		this.connectors = connectors.stream().collect(Collectors.toMap(Connector::id, Function.identity()));
		this.steps = steps.stream().collect(Collectors.toMap(Step::type, Function.identity()));
		this.environment = environment;
	}

	public List<Problem> check(WorkflowDraft draft) {
		var problems = new ArrayList<Problem>();
		if (!StringUtils.hasText(draft.name()) || draft.name().length() > MAX_NAME) {
			problems.add(new Problem(null, "needs a name of at most " + MAX_NAME + " characters", true));
		}
		checkTrigger(draft, problems);
		var nodes = draft.nodes();
		if (nodes.isEmpty() || nodes.size() > MAX_NODES) {
			problems.add(new Problem(null, "needs at least one step, and at most " + MAX_NODES, !nodes.isEmpty()));
			return problems;
		}
		if (nodes.stream().anyMatch(Objects::isNull) || draft.edges().stream().anyMatch(Objects::isNull)) {
			problems.add(new Problem(null, "a step or an edge is empty", true));
			return problems;
		}

		var ids = new HashSet<String>();
		for (var node : nodes) {
			if (node.id() == null || !STEP_ID.matcher(node.id()).matches()) {
				problems.add(new Problem(node.id(), "a step id may only hold letters, digits, '-' and '_'", true));
			}
			else if (!ids.add(node.id())) {
				problems.add(new Problem(node.id(), "step id used twice: " + node.id(), true));
			}
		}
		var parents = new HashMap<String, List<String>>();
		var edgesAreSound = true;
		for (var edge : draft.edges()) {
			for (var end : new String[] { edge.from(), edge.to() }) {
				if (end == null || !ids.contains(end)) {
					problems.add(new Problem(null, "an edge refers to unknown step " + end, true));
					edgesAreSound = false;
				}
			}
			parents.computeIfAbsent(edge.to(), to -> new ArrayList<>()).add(edge.from());
		}
		var shapeIsSound = ids.size() == nodes.size() && edgesAreSound;
		if (shapeIsSound) {
			try {
				new Graph(nodes, draft.edges());
			}
			catch (IllegalArgumentException e) {
				problems.add(new Problem(null, e.getMessage(), true));
				shapeIsSound = false;
			}
		}
		var inLoops = shapeIsSound ? checkLoops(draft, problems) : Set.<String>of();
		for (var node : nodes) {
			checkNode(node, shapeIsSound ? ancestors(node.id(), parents) : null,
					!shapeIsSound || inLoops.contains(node.id()), problems);
			if ("wait".equals(node.type()) && node.config().get("secret-env") instanceof String secretEnv) {
				// one that is not started by a webhook names no connector, and signs the generic way
				checkSigning(Objects.requireNonNullElse(draft.connector(), "generic"), secretEnv, node.id(), problems);
			}
		}
		if (shapeIsSound) {
			checkExits(draft, problems);
		}
		return problems;
	}

	/** @return the steps that are inside some loop */
	private Set<String> checkLoops(WorkflowDraft draft, List<Problem> problems) {
		var inLoops = new HashSet<String>();
		for (var loop : draft.nodes()) {
			if (!"loop".equals(loop.type())) {
				continue;
			}
			var body = Graph.loopBody(loop.id(), draft.edges());
			inLoops.addAll(body);
			for (var node : draft.nodes()) {
				if (body.contains(node.id()) && "wait".equals(node.type())) {
					problems.add(new Problem(node.id(), "a wait cannot be inside a loop", false));
				}
				if (body.contains(node.id()) && "loop".equals(node.type())) {
					problems.add(new Problem(node.id(), "a loop cannot be inside another", false));
				}
			}
			draft.edges().stream()
					.filter(edge -> body.contains(edge.to()) && !body.contains(edge.from())
							&& !(loop.id().equals(edge.from()) && Graph.EACH.equals(edge.port())))
					.findFirst()
					.ifPresent(edge -> problems.add(new Problem(edge.to(),
							"is inside loop " + loop.id() + ", so nothing outside the loop can lead to it", false)));
		}
		return inLoops;
	}

	private void checkExits(WorkflowDraft draft, List<Problem> problems) {
		var byId = draft.nodes().stream().collect(Collectors.toMap(Graph.Node::id, Function.identity()));
		for (var edge : draft.edges()) {
			var node = byId.get(edge.from());
			var step = node.type() == null ? null : steps.get(node.type());
			if (step == null || Graph.ERROR.equals(edge.port())) {
				continue;
			}
			if (edge.port() == null && !step.hasPlainExit()) {
				problems.add(new Problem(node.id(), "the arrow to " + edge.to() + " must leave from a named exit", false));
			}
			else if (edge.port() != null && !step.ports(node.config()).contains(edge.port())) {
				problems.add(new Problem(node.id(), "has no exit called " + edge.port(), false));
			}
		}
	}

	private void checkTrigger(WorkflowDraft draft, List<Problem> problems) {
		var trigger = draft.trigger();
		if (!trigger.isKnown()) {
			problems.add(new Problem(null, "unknown trigger " + trigger.type(), true));
			return;
		}
		if (trigger.isSchedule()) {
			try {
				trigger.check();
			}
			catch (IllegalArgumentException e) {
				problems.add(new Problem(null, e.getMessage(), false));
			}
		}
		if (trigger.isApp()) {
			checkApp(draft, problems);
		}
		if (!trigger.isWebhook()) {
			return;
		}
		checkSigning(draft.connector(), draft.secretEnv(), null, problems);
	}

	private void checkApp(WorkflowDraft draft, List<Problem> problems) {
		var app = Optional.ofNullable(draft.connector()).map(connectors::get).flatMap(Connector::appEvents)
				.orElse(null);
		if (app == null) {
			problems.add(new Problem(null, "there is no app " + draft.connector() + " to get events from", false));
			return;
		}
		var known = app.events().stream().map(AppEvents.EventType::id).collect(Collectors.toSet());
		var asked = draft.trigger().events();
		if (asked != null) {
			asked.stream().filter(event -> !known.contains(event))
					.forEach(event -> problems.add(new Problem(null, "unknown event " + event, false)));
		}
	}

	/** Events are only accepted if they can be verified. */
	private void checkSigning(String connectorId, String secretEnv, String node, List<Problem> problems) {
		var connector = connectors.get(connectorId);
		if (connector == null) {
			problems.add(new Problem(node, "unknown connector " + connectorId, false));
		}
		var secret = secretEnv == null ? null : environment.apply(secretEnv);
		if (!StringUtils.hasText(secret)) {
			problems.add(new Problem(node, "the secret " + secretEnv + " (secret-env) is not set", false));
		}
		else if (connector != null) {
			try {
				connector.webhookVerifier().requireValidSecret(secret);
			}
			catch (IllegalArgumentException e) {
				problems.add(new Problem(node, e.getMessage(), false));
			}
		}
	}

	/** @param earlier the steps that lead to this one, or null if the graph is too broken to tell */
	private void checkNode(Graph.Node node, Set<String> earlier, boolean inLoop, List<Problem> problems) {
		var step = node.type() == null ? null : steps.get(node.type());
		if (step == null) {
			problems.add(new Problem(node.id(), "unknown step type " + node.type(), false));
			return;
		}
		try {
			step.validate(node.config());
			// an undo request may also read the answer of its own step
			var rest = new LinkedHashMap<>(node.config());
			var undo = rest.remove("undo");
			checkExpressions(rest, step, earlier, inLoop, false);
			checkExpressions(undo, step, earlier, inLoop, true);
		}
		catch (IllegalArgumentException e) {
			problems.add(new Problem(node.id(), e.getMessage(), false));
		}
	}

	private void checkExpressions(Object config, Step step, Set<String> earlier, boolean inLoop, boolean undo) {
		Template.mapStrings(config, text -> {
			for (var path : Template.parse(text).paths()) {
				if (!(undo && path.getFirst().equals("output"))) {
					checkPath(path, step, earlier, inLoop);
				}
			}
			return text;
		}, key -> key);
	}

	private void checkPath(List<String> path, Step step, Set<String> earlier, boolean inLoop) {
		var name = path.size() > 1 ? path.get(1) : null;
		switch (path.getFirst()) {
			case "trigger" -> {
			}
			case "loop" -> {
				if (!inLoop) {
					throw new IllegalArgumentException("loop data can only be read by steps inside a loop");
				}
			}
			case "steps" -> {
				if (earlier != null && (name == null || !earlier.contains(name))) {
					throw new IllegalArgumentException("steps." + name + " is not an earlier step");
				}
			}
			case "secret" -> {
				if (!step.allowsSecrets()) {
					throw new IllegalArgumentException("a secret cannot be used in a " + step.type() + " step");
				}
				if (name == null || !StringUtils.hasText(environment.apply(SECRET_PREFIX + name))) {
					throw new IllegalArgumentException("no secret called " + name + " is saved (" + SECRET_PREFIX + name
							+ " for the owner)");
				}
			}
			default -> throw new IllegalArgumentException(
					"expressions can read trigger, steps, loop or secret, not " + path.getFirst());
		}
	}

	private static Set<String> ancestors(String id, Map<String, List<String>> parents) {
		var found = new HashSet<String>();
		var next = new ArrayList<>(parents.getOrDefault(id, List.of()));
		while (!next.isEmpty()) {
			var parent = next.removeLast();
			if (found.add(parent)) {
				next.addAll(parents.getOrDefault(parent, List.of()));
			}
		}
		return found;
	}
}
