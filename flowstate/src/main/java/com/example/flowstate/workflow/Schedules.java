package com.example.flowstate.workflow;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** When each switched-on scheduled workflow next runs. */
@Repository
public class Schedules {

	private final JdbcClient jdbc;
	private final Clock clock;

	Schedules(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * Brings the next time into line with the workflow. A change that leaves the schedule as it was keeps
	 * the time already set, so that saving does not skip a run that is about to happen.
	 */
	void follow(Workflow workflow) {
		var trigger = workflow.trigger();
		var next = workflow.enabled() && trigger.isSchedule() ? trigger.next(clock.instant()) : Optional.<Instant>empty();
		if (next.isEmpty()) {
			remove(workflow.id());
			return;
		}
		jdbc.sql("""
				insert into workflow_schedule (workflow_id, cron, time_zone, next_at) values (?, ?, ?, ?)
				on conflict (workflow_id) do update
					set cron = excluded.cron, time_zone = excluded.time_zone, next_at = excluded.next_at
					where (workflow_schedule.cron, workflow_schedule.time_zone)
						is distinct from (excluded.cron, excluded.time_zone)""")
				.params(workflow.id(), trigger.cron(), trigger.timeZone(), at(next.get()))
				.update();
	}

	/** The workflows whose time has come. */
	public List<Long> due(Instant now) {
		return jdbc.sql("select workflow_id from workflow_schedule where next_at <= ? order by next_at")
				.param(at(now))
				.query(Long.class)
				.list();
	}

	/**
	 * Holds the schedule until the transaction ends.
	 *
	 * @return the time that has come, or empty if it has not or someone else is dealing with it
	 */
	public Optional<Instant> claim(long workflowId, Instant now) {
		return jdbc.sql("""
				select next_at from workflow_schedule where workflow_id = ? and next_at <= ?
				for update skip locked""")
				.params(workflowId, at(now))
				.query((row, n) -> row.getObject("next_at", OffsetDateTime.class).toInstant())
				.optional();
	}

	public void moveTo(long workflowId, Instant next) {
		jdbc.sql("update workflow_schedule set next_at = ? where workflow_id = ?")
				.params(at(next), workflowId)
				.update();
	}

	public void remove(long workflowId) {
		jdbc.sql("delete from workflow_schedule where workflow_id = ?").param(workflowId).update();
	}

	private static OffsetDateTime at(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}
}
