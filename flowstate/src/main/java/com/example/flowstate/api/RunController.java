package com.example.flowstate.api;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.flowstate.engine.Replay;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.workflow.Graph;

/** Run history. */
@RestController
@RequestMapping("/api/runs")
class RunController {

	/** @param workflowId the workflow it came from, which may have been deleted since; null for very old runs */
	record Summary(long id, Long workflowId, String workflow, String status, Instant createdAt, Instant finishedAt) {
		static Summary of(RunStore.Run run) {
			return new Summary(run.id(), run.workflowId(), run.workflow(), run.status(), run.createdAt(),
					run.finishedAt());
		}
	}

	/** @param nodes the graph as it was when the run was created */
	record Detail(Summary run, List<Graph.Node> nodes, List<Graph.Edge> edges, List<RunStore.StepRun> steps,
			String body) {
	}

	private static final int LIST_SIZE = 100;
	private static final int BODY_PREVIEW_CHARS = 20_000;

	private final RunStore runs;
	private final Replay replay;

	RunController(RunStore runs, Replay replay) {
		this.runs = runs;
		this.replay = replay;
	}

	/** The latest, newest first. */
	@GetMapping
	List<Summary> list(@RequestParam(required = false) Long workflowId) {
		var found = workflowId == null ? runs.latest(LIST_SIZE) : runs.latestOf(workflowId, LIST_SIZE);
		return found.stream().map(Summary::of).toList();
	}

	@GetMapping("/{id}")
	Detail get(@PathVariable long id) {
		var run = runs.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var body = new String(runs.triggerBody(run.eventId()), StandardCharsets.UTF_8);
		return new Detail(Summary.of(run), run.graph().nodes(), run.graph().edges(), runs.steps(id),
				body.length() > BODY_PREVIEW_CHARS ? body.substring(0, BODY_PREVIEW_CHARS) + "…" : body);
	}

	/** A run that is not parked is left alone, for instance on a second click. */
	@PostMapping("/{id}/replay")
	Detail replay(@PathVariable long id) {
		get(id);
		replay.replay(id);
		return get(id);
	}
}
