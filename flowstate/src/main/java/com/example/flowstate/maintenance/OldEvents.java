package com.example.flowstate.maintenance;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes events, with their runs, once they are old and over. A run that can still go on is kept, and
 * so is its event.
 */
@Component
class OldEvents {

	private static final Logger LOG = LoggerFactory.getLogger(OldEvents.class);
	/** Deleted a few at a time, so that no transaction grows large. */
	private static final int BATCH = 500;

	private static final String DELETE = """
			delete from webhook_event where id in (
				select event.id from webhook_event event left join run on run.event_id = event.id
				where (run.status in ('succeeded', 'parked') and run.finished_at < ?
						-- an undo that is not finished keeps its run; a finished one is kept from then on
						and not exists (select 1 from undo where undo.run_id = run.id
							and (undo.status <> 'done' or undo.finished_at >= ?)))
					-- accepted before there were runs, and no longer queued
					or (run.id is null and event.received_at < ? and not exists (select 1 from scheduled_tasks job
						where job.task_name = 'run-workflow' and job.task_instance = event.id::text))
				limit ?)""";

	private static final String DELETE_SENT_TO_WAITS = """
			delete from wait_event where id in (
				select event.id from wait_event event
				where event.received_at < ? and not exists (select 1 from run_wait wait
					where wait.event_ref = event.id and wait.outcome is null)
				limit ?)""";

	private final JdbcClient jdbc;
	private final Duration retention;
	private final Clock clock;

	OldEvents(JdbcClient jdbc, @Value("${flowstate.retention}") Duration retention, Clock clock) {
		this.jdbc = jdbc;
		this.retention = retention;
		this.clock = clock;
	}

	/** @return how many events were deleted */
	@Scheduled(initialDelay = 1, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
	int delete() {
		if (!retention.isPositive()) {
			return 0;
		}
		var before = clock.instant().minus(retention).atOffset(ZoneOffset.UTC);
		var total = 0;
		int deleted;
		do {
			deleted = jdbc.sql(DELETE).params(before, before, before, BATCH).update();
			total += deleted;
		}
		while (deleted == BATCH);
		while (jdbc.sql(DELETE_SENT_TO_WAITS).params(before, BATCH).update() == BATCH) {
			// until none are left
		}
		if (total > 0) {
			LOG.info("deleted {} events older than {} days", total, retention.toDays());
		}
		return total;
	}
}
