package com.example.flowstate.webhook;

import com.example.flowstate.user.CurrentUser;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.flowstate.engine.RunJob;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.limits.LimitReached;
import com.example.flowstate.limits.Limits;
import com.example.flowstate.workflow.Workflow;
import com.github.kagkarlsson.scheduler.SchedulerClient;

/** Saves an event, its run and its job: all or none. */
@Service
public class EventIntake {

	private final JdbcClient jdbc;
	private final RunStore runs;
	private final SchedulerClient scheduler;
	private final CurrentUser user;
	private final Limits limits;

	EventIntake(JdbcClient jdbc, RunStore runs, SchedulerClient scheduler, CurrentUser user, Limits limits) {
		this.limits = limits;
		this.user = user;
		this.jdbc = jdbc;
		this.runs = runs;
		this.scheduler = scheduler;
	}

	/** @return the ID of the new run, or empty if this workflow has already seen the event ID */
	@Transactional(noRollbackFor = LimitReached.class)
	public Optional<Long> accept(Workflow workflow, String eventId, byte[] body) {
		return accept(workflow, eventId, body, null);
	}

	/** @param kind what kind of event, for an app that says so outside the body */
	@Transactional(noRollbackFor = LimitReached.class)
	public Optional<Long> accept(Workflow workflow, String eventId, byte[] body, String kind) {
		jdbc.sql("select owner_id from workflow where id = ?").param(workflow.id()).query(Long.class).optional()
				.or(user::find).ifPresent(limits::requireRoomForRun);
		return jdbc.sql("""
				insert into webhook_event (workflow_id, workflow, event_id, body, kind, owner_id)
				values (?, ?, ?, ?, ?, coalesce((select owner_id from workflow where id = ?), ?))
				on conflict (workflow_id, event_id) do nothing
				returning id""")
				// the workflow's owner; failing that, whoever this is being done for
				.params(workflow.id(), workflow.name(), eventId, body, kind, workflow.id(), user.find().orElse(null))
				.query(Long.class)
				.optional()
				.flatMap(id -> {
					scheduler.scheduleIfNotExists(RunJob.TASK.instance(Long.toString(id)).build(), Instant.now());
					return runs.create(id, workflow.name(), workflow.graph());
				});
	}
}
