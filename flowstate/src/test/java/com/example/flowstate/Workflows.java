package com.example.flowstate;

import java.util.List;

import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Workflow;

/** A workflow that exists only for the test that hands it to the intake. */
public final class Workflows {

	private Workflows() {
	}

	public static Workflow line(long id, String name, Workflow.Step... steps) {
		return new Workflow(id, name, "unused", "generic", "unused", true, 1, Graph.line(List.of(steps)));
	}
}
