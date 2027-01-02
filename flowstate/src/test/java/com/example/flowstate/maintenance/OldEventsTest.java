package com.example.flowstate.maintenance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.example.flowstate.IntegrationTest;
import com.example.flowstate.NoWorker;
import com.example.flowstate.Workflows;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.Workflow;

@IntegrationTest
@Import(NoWorker.class)
class OldEventsTest {

	@Autowired
	OldEvents old;

	@Autowired
	EventIntake intake;

	@Autowired
	JdbcClient jdbc;

	@BeforeEach
	void empty() {
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
	}

	@Test
	void finishedRunsAreDeletedWithTheirEventsAfterTheRetentionTime() {
		run("old-success", "succeeded", 31);
		run("old-parked", "parked", 31);
		run("recent", "succeeded", 29);

		assertThat(old.delete()).isEqualTo(2);

		assertThat(events()).containsExactly("recent");
		assertThat(jdbc.sql("select count(*) from run").query(Long.class).single()).isOne();
	}

	/** However old: these still have work to do. */
	@Test
	void unfinishedRunsAreKept() {
		for (var status : List.of("queued", "running", "waiting", "retrying", "paused")) {
			run(status, status, 400);
		}

		assertThat(old.delete()).isZero();
	}

	@Test
	void anOldEventWithoutARunGoesUnlessItIsStillQueued() {
		var sql = """
				insert into webhook_event (workflow, event_id, body, received_at, owner_id)
				values ('w', ?, ''::bytea, now() - interval '31 days', (select id from app_user where owner)) returning id""";
		jdbc.sql(sql).param("forgotten").query(Long.class).single();
		var queued = jdbc.sql(sql).param("queued").query(Long.class).single();
		jdbc.sql("""
				insert into scheduled_tasks (task_name, task_instance, execution_time, picked, version)
				values ('run-workflow', ?, now(), false, 1)""").param(Long.toString(queued)).update();

		old.delete();

		assertThat(events()).containsExactly("queued");
	}

	@Test
	void moreThanOneBatchIsDeletedInOneGo() {
		jdbc.sql("""
				insert into webhook_event (workflow, event_id, body, received_at, owner_id)
				select 'w', n::text, ''::bytea, now() - interval '31 days', (select id from app_user where owner) from generate_series(1, 1200) n""").update();

		assertThat(old.delete()).isEqualTo(1200);
	}

	@Test
	void oldEventsSentToWaitsAreDeletedToo() {
		jdbc.sql("delete from wait_event").update();
		jdbc.sql("""
				insert into wait_event (address, event_id, body, received_at)
				values ('a', 'old', ''::bytea, now() - interval '31 days'), ('a', 'new', ''::bytea, now())""").update();

		old.delete();

		assertThat(jdbc.sql("select event_id from wait_event").query(String.class).list()).containsExactly("new");
	}

	@Test
	void zeroDaysMeansKeepEverything() {
		run("ancient", "succeeded", 4000);

		assertThat(new OldEvents(jdbc, Duration.ZERO, java.time.Clock.systemUTC()).delete()).isZero();
	}

	private void run(String eventId, String status, int daysAgo) {
		var id = intake.accept(Workflows.line(1000, "w", new Workflow.Step("log")), eventId, new byte[0]).orElseThrow();
		jdbc.sql("delete from scheduled_tasks").update();
		jdbc.sql("""
				update run set status = ?, finished_at = case when ? in ('succeeded', 'parked')
					then now() - make_interval(days => ?) end where id = ?""")
				.params(status, status, daysAgo, id).update();
		jdbc.sql("""
				update webhook_event set received_at = now() - make_interval(days => ?) where event_id = ?""")
				.params(daysAgo, eventId).update();
	}

	private List<String> events() {
		return jdbc.sql("select event_id from webhook_event order by event_id").query(String.class).list();
	}
}
