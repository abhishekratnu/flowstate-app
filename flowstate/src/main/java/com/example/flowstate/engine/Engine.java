package com.example.flowstate.engine;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.ReconnectNeeded;
import com.example.flowstate.waiting.Waits;
import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.WorkflowStore;

import tools.jackson.databind.json.JsonMapper;

/** Runs the steps of a run that have not yet succeeded, saving each as it finishes. */
@Component
class Engine {

	/** What should happen to the job. */
	sealed interface Outcome {
		/** Names of the connections that hold a step of the run. */
		default Set<String> heldBy() {
			return Set.of();
		}
	}

	record Done() implements Outcome {
	}

	/** For a retry, or when a delay ends. */
	record RunAgainAfter(Duration delay, Set<String> heldBy) implements Outcome {
	}

	/** Nothing can go on until a connection works again. */
	record Pause(long runId, Set<String> heldBy) implements Outcome {
	}

	record Park(long runId) implements Outcome {
	}

	/** The shortest sleep before looking at a wait again. */
	private static final Duration SOON = Duration.ofMillis(200);
	private static final Logger LOG = LoggerFactory.getLogger(Engine.class);

	private final RunStore runs;
	private final WorkflowStore workflows;
	private final StepRunner steps;
	private final List<Duration> retryDelays;
	private final JsonMapper json;
	private final Clock clock;
	private final Waits waits;

	Engine(Waits waits, RunStore runs, WorkflowStore workflows, StepRunner steps,
			@Value("${flowstate.retry-delays}") List<Duration> retryDelays, JsonMapper json, Clock clock) {
		this.waits = waits;
		this.json = json;
		this.clock = clock;
		this.runs = runs;
		this.workflows = workflows;
		this.steps = steps;
		this.retryDelays = List.copyOf(retryDelays);
	}

	Outcome execute(long eventId) {
		var run = runs.findByEvent(eventId).or(() -> createMissingRun(eventId)).orElse(null);
		if (run == null || run.status().equals("succeeded")) {
			return new Done();
		}
		runs.setStatus(run.id(), "running");
		var body = runs.triggerBody(eventId);
		var walk = new Walk(run, body, steps.parse(body), runs.triggerKind(eventId), runs.progress(run.id()));
		var inLoops = new HashSet<String>();
		for (var node : run.graph().nodes()) {
			if (node.type().equals("loop")) {
				inLoops.addAll(Graph.loopBody(node.id(), run.graph().edges()));
			}
		}
		var outside = run.graph().inOrder().stream().filter(node -> !inLoops.contains(node.id())).toList();
		walk.through(outside, -1, new HashMap<>(), new HashMap<>(), null);

		// anything still to come matters more than what has failed for good
		if (walk.wakeIn != null) {
			runs.setStatus(run.id(), walk.delaying ? "waiting" : "retrying");
			return new RunAgainAfter(walk.wakeIn, walk.heldBy);
		}
		if (!walk.heldBy.isEmpty()) {
			return new Pause(run.id(), walk.heldBy);
		}
		if (walk.failed) {
			return new Park(run.id());
		}
		runs.setStatus(run.id(), "succeeded");
		return new Done();
	}

	/** The exit a finished step left by. A step that was left out, or stopped the run there, took none. */
	private record Exit(boolean taken, String port) {
		static final Exit NONE = new Exit(false, null);
	}

	/** One pass over the graph, doing whatever can be done now. */
	private class Walk {

		private final RunStore.Run run;
		private final byte[] body;
		private final Object event;
		private final String kind;
		private final Map<RunStore.StepKey, RunStore.Progress> progress;
		// one more attempt than there are delays between them
		private final int maxAttempts = retryDelays.size() + 1;

		/** How long until something can go on, or null. */
		private Duration wakeIn;
		/** Whether a delay step is among what is being waited for. */
		private boolean delaying;
		/** Whether a step has failed with no attempts left and no error path. */
		private boolean failed;
		/** Connections that steps are waiting for. */
		private final Set<String> heldBy = new HashSet<>();

		Walk(RunStore.Run run, byte[] body, Object event, String kind,
				Map<RunStore.StepKey, RunStore.Progress> progress) {
			this.kind = kind;
			this.run = run;
			this.body = body;
			this.event = event;
			this.progress = progress;
		}

		/**
		 * Branches do not hold each other up: a step that cannot finish only holds back the steps after it.
		 *
		 * @param nodes in an order where each comes after those leading to it
		 * @param item the loop item being worked on, or -1
		 * @param exits of the steps finished so far, added to as this goes
		 * @return whether every node is finished with
		 */
		boolean through(List<Graph.Node> nodes, int item, Map<String, Exit> exits, Map<String, Object> outputs,
				Map<String, Object> loop) {
			var complete = true;
			for (var node : nodes) {
				var incoming = run.graph().edges().stream().filter(e -> e.to().equals(node.id())).toList();
				if (incoming.stream().anyMatch(e -> !exits.containsKey(e.from()))) {
					complete = false;
					continue;
				}
				var followed = incoming.stream().filter(e -> {
					var exit = exits.get(e.from());
					return exit.taken() && Objects.equals(exit.port(), e.port());
				}).toList();
				if (!incoming.isEmpty() && followed.isEmpty()) {
					exits.put(node.id(), Exit.NONE);
					continue;
				}
				var inputs = new LinkedHashMap<String, Object>();
				followed.stream().filter(e -> outputs.containsKey(e.from()))
						.forEach(e -> inputs.put(e.from(), outputs.get(e.from())));
				var exit = step(node, item, outputs, loop, inputs);
				if (exit != null && node.type().equals("loop") && exit.taken() && exit.port() == null) {
					exit = repeat(node, outputs) ? exit : null;
				}
				if (exit == null) {
					complete = false;
				}
				else {
					exits.put(node.id(), exit);
				}
			}
			return complete;
		}

		/** Runs the loop's steps for one item after another, and then adds their results to its output. */
		private boolean repeat(Graph.Node loop, Map<String, Object> outputs) {
			var inside = Graph.loopBody(loop.id(), run.graph().edges());
			var nodes = run.graph().inOrder().stream().filter(node -> inside.contains(node.id())).toList();
			var ends = inside.stream()
					.filter(id -> run.graph().edges().stream().noneMatch(e -> e.from().equals(id)))
					.toList();
			@SuppressWarnings("unchecked")
			var output = new LinkedHashMap<>((Map<String, Object>) outputs.get(loop.id()));
			var items = (List<?>) output.get("items");
			var results = new ArrayList<Map<String, Object>>();
			for (int i = 0; i < items.size(); i++) {
				var data = new LinkedHashMap<String, Object>();
				data.put("item", items.get(i));
				data.put("index", i);
				var exits = new HashMap<String, Exit>();
				exits.put(loop.id(), new Exit(true, Graph.EACH));
				var own = new HashMap<>(outputs);
				// one at a time: the next item waits for this one
				if (!through(nodes, i, exits, own, data)) {
					return false;
				}
				var result = new LinkedHashMap<String, Object>();
				ends.stream().filter(own::containsKey).forEach(id -> result.put(id, own.get(id)));
				results.add(result);
			}
			output.put("results", results);
			outputs.put(loop.id(), output);
			return true;
		}

		/** @return the exit taken, or null if the step is not finished with */
		private Exit step(Graph.Node node, int item, Map<String, Object> outputs, Map<String, Object> loop,
				Map<String, Object> inputs) {
			var before = progress.get(new RunStore.StepKey(node.id(), item));
			var status = before == null ? "" : before.status();
			if (status.equals("waiting") && node.type().equals("wait")) {
				var exit = resolved(node, item, outputs);
				if (exit == null) {
					// the database decides when it is due, and its clock may be a little behind
					var left = Duration.between(clock.instant(), before.resumeAt());
					wake(left.compareTo(SOON) > 0 ? left : SOON, true);
				}
				return exit;
			}
			if (status.equals("waiting")) {
				var left = Duration.between(clock.instant(), before.resumeAt());
				if (left.isPositive()) {
					wake(left, true);
					return null;
				}
				runs.waitOver(run.id(), node.id(), item);
			}
			if (status.equals("succeeded") || status.equals("waiting")) {
				outputs.put(node.id(), json.readValue(before.output(), Object.class));
				return before.stops() ? Exit.NONE : new Exit(true, before.port());
			}
			if (status.equals("failed")) {
				if (before.handled()) {
					outputs.put(node.id(), Map.of("error", before.error()));
					return new Exit(true, Graph.ERROR);
				}
				if (before.resumeAt() != null) {
					var left = Duration.between(clock.instant(), before.resumeAt());
					if (left.isPositive()) {
						wake(left, false);
						return null;
					}
				}
				else if (before.attempts() >= maxAttempts) {
					failed = true;
					return null;
				}
			}
			var attempt = runs.startStep(run.id(), node, item);
			if (attempt > maxAttempts) {
				// every attempt was used up without a result: the process stopped during each
				return giveUp(node, item, outputs, "stopped before finishing, too many times");
			}
			try {
				var result = steps.run(node, run.workflow(), run.id(), body, event, kind, outputs, loop, inputs);
				if (result.await() != null) {
					var deadline = waits.register(run.id(), node.id(), result.await());
					var waiting = new LinkedHashMap<Object, Object>((Map<?, ?>) result.output());
					waiting.put("until", deadline.toString());
					runs.stepWaiting(run.id(), node.id(), item, waiting, deadline);
					// the event may be here already
					var exit = resolved(node, item, outputs);
					if (exit == null) {
						wake(Duration.between(clock.instant(), deadline), true);
					}
					return exit;
				}
				if (result.waitFor() != null) {
					runs.stepWaiting(run.id(), node.id(), item, result.output(), clock.instant().plus(result.waitFor()));
					wake(result.waitFor(), true);
					return null;
				}
				runs.stepSucceeded(run.id(), node.id(), item, result.output(), result.stops(), result.port(),
						node.config().get("undo") instanceof Map<?, ?> undo && undo.get("connection") != null
								? String.valueOf(undo.get("connection")) : null);
				// read back through JSON, so later steps see the same whether or not there was a pause
				outputs.put(node.id(), json.readValue(json.writeValueAsString(result.output()), Object.class));
				return result.stops() ? Exit.NONE : new Exit(true, result.port());
			}
			catch (ReconnectNeeded e) {
				runs.stepPaused(run.id(), node.id(), item, e.getMessage(), e.connection());
				heldBy.add(e.connection());
				return null;
			}
			catch (Exception e) {
				LOG.warn("run {}, {} failed on attempt {} of {}", run.id(), node.id(), attempt, maxAttempts, e);
				if (attempt >= maxAttempts) {
					return giveUp(node, item, outputs, StepRunner.describe(e));
				}
				var delay = retryDelays.get(attempt - 1);
				runs.stepFailed(run.id(), node.id(), item, StepRunner.describe(e), clock.instant().plus(delay), false);
				wake(delay, false);
				return null;
			}
		}

		/** @return the exit of a wait that is over, or null */
		private Exit resolved(Graph.Node node, int item, Map<String, Object> outputs) {
			var resolution = waits.resolve(run.id(), node.id()).orElse(null);
			if (resolution == null) {
				return null;
			}
			runs.stepSucceeded(run.id(), node.id(), item, resolution.output(), false, resolution.port(), null);
			outputs.put(node.id(), json.readValue(json.writeValueAsString(resolution.output()), Object.class));
			return new Exit(true, resolution.port());
		}

		private Exit giveUp(Graph.Node node, int item, Map<String, Object> outputs, String error) {
			var handled = run.graph().edges().stream()
					.anyMatch(e -> e.from().equals(node.id()) && Graph.ERROR.equals(e.port()));
			runs.stepFailed(run.id(), node.id(), item, error, null, handled);
			if (!handled) {
				failed = true;
				return null;
			}
			outputs.put(node.id(), Map.of("error", error));
			return new Exit(true, Graph.ERROR);
		}

		private void wake(Duration in, boolean delay) {
			wakeIn = wakeIn == null || in.compareTo(wakeIn) < 0 ? in : wakeIn;
			delaying |= delay;
		}
	}

	/** For an event that was queued before runs existed. */
	private Optional<RunStore.Run> createMissingRun(long eventId) {
		var workflow = runs.eventWorkflow(eventId).flatMap(workflows::findByName);
		if (workflow.isEmpty()) {
			LOG.warn("event {} has no run and its workflow no longer exists", eventId);
		}
		workflow.ifPresent(found -> runs.create(eventId, found.name(), found.graph()));
		return runs.findByEvent(eventId);
	}
}
