package com.example.flowstate.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.flowstate.NoWorker;
import com.example.flowstate.WebhookTest;
import com.example.flowstate.Workflows;
import com.example.flowstate.workflow.Workflow;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskInstance;

@WebhookTest
@Import(NoWorker.class)
class EventIntakeTest {

	static final Workflow FIRST = Workflows.line(1000, "first", new Workflow.Step("log"));

	@Autowired
	EventIntake intake;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transaction;

	@MockitoSpyBean
	SchedulerClient scheduler;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("delete from webhook_event").update();
		jdbc.sql("delete from scheduled_tasks").update();
	}

	/** Both writes must belong to the surrounding transaction, or one could outlive the other. */
	@Test
	void eventAndJobRollBackTogether() {
		transaction.executeWithoutResult(status -> {
			intake.accept(FIRST, "evt_1", new byte[0]);
			assertThat(count("webhook_event")).isOne();
			assertThat(count("scheduled_tasks")).isOne();
			status.setRollbackOnly();
		});

		assertThat(count("webhook_event")).isZero();
		assertThat(count("run")).isZero();
		assertThat(count("scheduled_tasks")).isZero();
	}

	@Test
	void ifQueuingFailsTheEventIsNotKeptSoTheSenderCanRetry() {
		doThrow(new IllegalStateException("queue down"))
				.when(scheduler).scheduleIfNotExists(any(TaskInstance.class), any(Instant.class));

		assertThatThrownBy(() -> intake.accept(FIRST, "evt_1", new byte[0])).hasMessage("queue down");

		assertThat(count("webhook_event")).isZero();
	}

	private long count(String table) {
		return jdbc.sql("select count(*) from " + table).query(Long.class).single();
	}
}
