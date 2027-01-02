package com.example.flowstate.waiting;

import static com.example.flowstate.waiting.WaitTests.await;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.example.flowstate.FlowstateApplication;
import com.example.flowstate.IntegrationTest;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.workflow.WorkflowService;

/** The whole application is stopped while a run waits, and another one started on the same database. */
class RestartTest {

	@Test
	void aWaitingRunGoesOnAfterARestart() {
		try (var database = new PostgreSQLContainer("postgres:18-alpine")) {
			database.start();
			long run;
			String address;
			try (var first = app(database)) {
				first.getBean(com.example.flowstate.user.CurrentUser.class).actAsOwner();
				var waiting = WaitTests.invoice("restart", "1h");
				var nodes = waiting.nodes().stream().map(node -> node.type().equals("record")
						? new com.example.flowstate.workflow.Graph.Node(node.id(), "log") : node).toList();
				var draft = new com.example.flowstate.workflow.WorkflowDraft(waiting.name(), waiting.connector(),
						waiting.secretEnv(), nodes, waiting.edges());
				var workflow = first.getBean(WorkflowService.class).create(draft);
				address = WaitTests.address(workflow.graph());
				run = first.getBean(EventIntake.class)
						.accept(workflow, "one", "{\"order_id\":\"A\"}".getBytes()).orElseThrow();
				await(() -> status(first, run).equals("waiting"));
				com.example.flowstate.user.CurrentUser.stopActing();
			}
			try (var second = app(database)) {
				var port = second.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
				assertThat(WaitTests.send(port, address, WaitTests.payment("A"))).isEqualTo(202);
				await(() -> second.getBean(JdbcClient.class)
						.sql("select count(*) from run_step where run_id = ? and node_id = 'thanks'")
						.param(run).query(Long.class).single() == 1);
			}
		}
	}

	private static String status(ConfigurableApplicationContext app, long run) {
		return app.getBean(JdbcClient.class).sql("select status from run where id = ?").param(run)
				.query(String.class).single();
	}

	private static ConfigurableApplicationContext app(PostgreSQLContainer database) {
		return SpringApplication.run(FlowstateApplication.class, "--server.port=0",
				"--spring.datasource.url=" + database.getJdbcUrl(),
				"--spring.datasource.username=" + database.getUsername(),
				"--spring.datasource.password=" + database.getPassword(),
				"--flowstate.owner.username=owner",
				"--flowstate.owner.password-hash=" + IntegrationTest.PASSWORD_HASH,
				"--db-scheduler.polling-interval=50ms", "--flowstate.retry-delays=10ms",
				"--PAY_WEBHOOK_SECRET=" + WaitTests.SECRET);
	}
}
