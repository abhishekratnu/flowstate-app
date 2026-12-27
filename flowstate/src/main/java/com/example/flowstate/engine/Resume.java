package com.example.flowstate.engine;

import java.time.Instant;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.ConnectionReady;
import com.example.flowstate.waiting.WaitArrived;
import com.github.kagkarlsson.scheduler.SchedulerClient;

/** Lets held runs go on, in the transaction that brings what they were held for. */
@Component
class Resume {

	private final RunStore runs;
	private final SchedulerClient scheduler;

	Resume(RunStore runs, SchedulerClient scheduler) {
		this.runs = runs;
		this.scheduler = scheduler;
	}

	/** One that is being worked on right now is left alone: the worker looks again when it is done. */
	@EventListener
	void on(WaitArrived arrived) {
		scheduler.tryReschedule(RunJob.TASK.instance(Long.toString(arrived.runEventId())).build(), Instant.now());
	}

	@EventListener
	void on(ConnectionReady ready) {
		for (var held : runs.releaseHeldBy(ready.name())) {
			var job = RunJob.TASK.instance(Long.toString(held.eventId())).build();
			if (held.paused()) {
				scheduler.scheduleIfNotExists(job, Instant.now());
			}
			else {
				// one that is being worked on right now is left alone: the worker looks again when it is done
				scheduler.tryReschedule(job, Instant.now());
			}
		}
	}
}
