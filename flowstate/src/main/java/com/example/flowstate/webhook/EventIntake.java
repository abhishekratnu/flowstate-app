package com.example.flowstate.webhook;

import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.flowstate.engine.RunJob;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.workflow.Workflow;
import com.github.kagkarlsson.scheduler.SchedulerClient;

/** Saves an event, its run and its job: all or none. */
@Service
public class EventIntake {

	private final JdbcClient jdbc;
	private final RunStore runs;
	private final SchedulerClient scheduler;

	EventIntake(JdbcClient jdbc, RunStore runs, SchedulerClient scheduler) {
		this.jdbc = jdbc;
		this.runs = runs;
		this.scheduler = scheduler;
	}

	/** @return the ID of the new run, or empty if this workflow has already seen the event ID */
	@Transactional
	public Optional<Long> accept(Workflow workflow, String eventId, byte[] body) {
		return jdbc.sql("""
				insert into webhook_event (workflow_id, workflow, event_id, body) values (?, ?, ?, ?)
				on conflict (workflow_id, event_id) do nothing
				returning id""")
				.params(workflow.id(), workflow.name(), eventId, body)
				.query(Long.class)
				.optional()
				.flatMap(id -> {
					scheduler.scheduleIfNotExists(RunJob.TASK.instance(Long.toString(id)).build(), Instant.now());
					return runs.create(id, workflow.name(), workflow.graph());
				});
	}
}
