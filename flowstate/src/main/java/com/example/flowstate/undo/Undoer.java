package com.example.flowstate.undo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.ReconnectNeeded;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.engine.StepRunner;
import com.example.flowstate.engine.steps.HttpStep;

/**
 * Sends the undo requests of a run one at a time, saying so before each. One found already marked as
 * being sent was interrupted: whether it arrived is unknown, and it is not sent again by itself.
 */
@Component
class Undoer {

	private static final Logger LOG = LoggerFactory.getLogger(Undoer.class);

	private final UndoStore store;
	private final UndoPlan plan;
	private final RunStore runs;
	private final HttpStep http;

	Undoer(UndoStore store, UndoPlan plan, RunStore runs, HttpStep http) {
		this.store = store;
		this.plan = plan;
		this.runs = runs;
		this.http = http;
	}

	/** @return how the undo now stands: {@code done}, or {@code stopped} at one that needs the owner */
	String work(long runId) {
		var who = store.find(runId).map(UndoStore.Head::requestedBy).orElse(null);
		if (who == null) {
			return "done";
		}
		var run = runs.find(runId).orElseThrow();
		store.status(runId, "running");
		for (var action : store.actions(runId)) {
			var request = action.method() + " " + action.url();
			switch (action.status()) {
				case "pending" -> {
					if (!store.move(runId, action.id(), "pending", "sending", null)) {
						return "stopped";
					}
				}
				case "sending" -> {
					store.move(runId, action.id(), "sending", "unknown",
							"the app stopped while sending it, so whether it arrived is unknown");
					store.record(runId, who, "outcome unknown: " + request);
					return "stopped";
				}
				case "failed", "unknown" -> {
					return "stopped";
				}
				default -> {
					continue;
				}
			}
			try {
				http.undo(plan.context(run, action.node(), action.item()));
				store.move(runId, action.id(), "sending", "done", null);
				store.record(runId, who, "undone: " + request);
			}
			catch (Exception e) {
				// only these say for certain that nothing happened at the other end
				var certain = e instanceof HttpStep.NotDone || e instanceof ReconnectNeeded
						|| e instanceof IllegalArgumentException;
				var status = certain ? "failed" : "unknown";
				LOG.warn("undoing run {}, {} {}: {}", runId, action.node(), status, e.getMessage());
				store.move(runId, action.id(), "sending", status, StepRunner.describe(e));
				store.record(runId, who, (certain ? "failed: " : "outcome unknown: ") + request);
				return "stopped";
			}
		}
		return "done";
	}
}
