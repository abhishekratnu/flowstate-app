package com.example.flowstate.engine;

import java.util.List;
import java.util.Map;

/** A kind of step. Each implementation is a bean. */
public interface Step {

	/** The name a workflow uses to pick this step. */
	String type();

	/**
	 * Checks the settings when the workflow is loaded. Expressions are still unrendered.
	 *
	 * @throws IllegalArgumentException saying what is wrong
	 */
	void validate(Map<String, Object> config);

	/** How the editor shows this step. Without a form of its own it takes any names and values. */
	default StepInfo info() {
		return new StepInfo(type(), "", List.of(), true);
	}

	/** Whether {@code {{secret.NAME}}} may be used. Only for steps that keep the value out of history. */
	default boolean allowsSecrets() {
		return false;
	}

	/**
	 * The named exits these settings give the step, besides "error", which every step has.
	 */
	default List<String> ports(Map<String, Object> config) {
		return List.of();
	}

	/** Whether it changes something outside that an undo would be expected to reverse, and cannot. */
	default boolean actsOutside() {
		return false;
	}

	/** Whether arrows can also leave without naming an exit. */
	default boolean hasPlainExit() {
		return true;
	}

	/**
	 * May run more than once for the same node: after a failure, or if the process stopped before the
	 * result was saved.
	 */
	StepResult run(StepContext context) throws Exception;
}
