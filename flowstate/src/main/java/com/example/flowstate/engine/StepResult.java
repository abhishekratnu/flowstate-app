package com.example.flowstate.engine;

import java.time.Duration;

/**
 * @param output kept in run history, and readable by later steps
 * @param stops whether the steps after this one are left out
 * @param waitFor how long to hold the run before going on, or null
 * @param port the exit to leave by, or null for the ordinary one
 * @param await what to wait for before going on, or null
 */
public record StepResult(Object output, boolean stops, Duration waitFor, String port, Await await) {

	public StepResult(Object output, boolean stops, Duration waitFor, String port) {
		this(output, stops, waitFor, port, null);
	}

	public StepResult(Object output, boolean stops, Duration waitFor) {
		this(output, stops, waitFor, null);
	}

	public static StepResult of(Object output) {
		return new StepResult(output, false, null, null);
	}

	public static StepResult through(String port, Object output) {
		return new StepResult(output, false, null, port);
	}
}
