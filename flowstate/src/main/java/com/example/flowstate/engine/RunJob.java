package com.example.flowstate.engine;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;

/** The job that carries out a run. Its instance ID is the ID of the event. */
public final class RunJob {

	public static final TaskDescriptor<Void> TASK = TaskDescriptor.of("run-workflow");

	private RunJob() {
	}
}
