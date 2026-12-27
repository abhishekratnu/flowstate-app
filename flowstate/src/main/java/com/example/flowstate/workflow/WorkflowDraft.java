package com.example.flowstate.workflow;

import java.util.List;

/**
 * A workflow as someone wants to save it, not yet checked. The lists are kept apart from {@link Graph},
 * which refuses a broken shape, so that {@link Validator} can say what is wrong with it.
 */
public record WorkflowDraft(String name, String connector, String secretEnv, List<Graph.Node> nodes,
		List<Graph.Edge> edges, Long onFailure, Trigger trigger) {

	public WorkflowDraft(String name, String connector, String secretEnv, List<Graph.Node> nodes,
			List<Graph.Edge> edges) {
		this(name, connector, secretEnv, nodes, edges, null, null);
	}

	public WorkflowDraft(String name, String connector, String secretEnv, List<Graph.Node> nodes,
			List<Graph.Edge> edges, Long onFailure) {
		this(name, connector, secretEnv, nodes, edges, onFailure, null);
	}

	public WorkflowDraft {
		nodes = nodes == null ? List.of() : nodes;
		edges = edges == null ? List.of() : edges;
		trigger = trigger == null ? Trigger.WEBHOOK : trigger;
	}

	public static WorkflowDraft of(Workflow workflow) {
		return new WorkflowDraft(workflow.name(), workflow.connector(), workflow.secretEnv(),
				workflow.graph().nodes(), workflow.graph().edges(), workflow.onFailure(), workflow.trigger());
	}
}
