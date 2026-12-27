package com.example.flowstate;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.github.kagkarlsson.scheduler.Scheduler;

@IntegrationTest
class FlowstateApplicationTests {

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ApplicationContext context;

	@Test
	void flywayCreatesTheSchedulerTable() {
		assertThat(jdbc.sql("select version from flyway_schema_history where success").query(String.class).list())
				.contains("1");
		assertThat(jdbc.sql("select count(*) from scheduled_tasks").query(Long.class).single()).isZero();
	}

	@Test
	void theWorkerIsRunning() {
		assertThat(context.getBean(Scheduler.class).getSchedulerState().isStarted()).isTrue();
	}
}
