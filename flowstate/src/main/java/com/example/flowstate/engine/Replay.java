package com.example.flowstate.engine;

import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.github.kagkarlsson.scheduler.SchedulerClient;

/** Gives a parked run a fresh set of attempts, starting at the step that failed. */
@Service
public class Replay {

	private final RunStore runs;
	private final SchedulerClient scheduler;

	Replay(RunStore runs, SchedulerClient scheduler) {
		this.runs = runs;
		this.scheduler = scheduler;
	}

	/** @return false if there is no such parked run */
	@Transactional
	public boolean replay(long runId) {
		var eventId = runs.requeueParked(runId);
		eventId.ifPresent(id -> scheduler.scheduleIfNotExists(
				RunJob.TASK.instance(Long.toString(id)).build(), Instant.now()));
		return eventId.isPresent();
	}
}
