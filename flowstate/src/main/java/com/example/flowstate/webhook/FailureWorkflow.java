package com.example.flowstate.webhook;

import java.util.LinkedHashMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.example.flowstate.engine.RunParked;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.limits.LimitReached;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowStore;

import tools.jackson.databind.json.JsonMapper;

/** When a run is parked, starts the workflow its own one names for that. */
@Component
class FailureWorkflow {

	private static final Logger LOG = LoggerFactory.getLogger(FailureWorkflow.class);

	private final RunStore runs;
	private final WorkflowStore workflows;
	private final EventIntake intake;
	private final JsonMapper json;

	FailureWorkflow(RunStore runs, WorkflowStore workflows, EventIntake intake, JsonMapper json) {
		this.runs = runs;
		this.workflows = workflows;
		this.intake = intake;
		this.json = json;
	}

	@EventListener
	void on(RunParked parked) {
		var run = runs.find(parked.runId()).orElse(null);
		if (run == null || run.workflowId() == null || runs.isFailureHandler(run.id()).orElse(true)) {
			return;
		}
		var target = workflows.find(run.workflowId()).map(Workflow::onFailure).flatMap(id -> workflows.find(id.longValue())).orElse(null);
		if (target == null) {
			return;
		}
		if (!target.enabled()) {
			LOG.warn("run {} was parked, but its failure workflow '{}' is switched off", run.id(), target.name());
			return;
		}
		var body = new LinkedHashMap<String, Object>();
		body.put("workflow", run.workflow());
		body.put("runId", run.id());
		body.put("errors", runs.steps(run.id()).stream()
				.filter(step -> step.error() != null)
				.map(step -> {
					var error = new LinkedHashMap<String, Object>();
					error.put("step", step.nodeId());
					error.put("message", step.error());
					return error;
				})
				.toList());
		try {
			intake.accept(target, "failure." + run.id() + "." + UUID.randomUUID(), json.writeValueAsBytes(body))
					.ifPresent(runs::markFailureHandler);
		}
		catch (LimitReached e) {
			LOG.warn("run {}: its failure workflow was not started: {}", run.id(), e.getMessage());
		}
	}
}
