package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.example.flowstate.NoWorker;
import com.example.flowstate.WebhookTest;

@WebhookTest
@Import(NoWorker.class)
class FileImportTest {

	@Autowired
	FileImport fileImport;

	@Autowired
	WorkflowService workflows;

	@Autowired
	WorkflowStore store;

	@Autowired
	JdbcClient jdbc;

	/** The database is in charge after the first import: a restart must not bring anything back. */
	@Test
	void eachWorkflowIsImportedOnlyOnce() {
		var first = store.findByName("first").orElseThrow();
		assertThat(first.enabled()).isTrue();
		assertThat(first.hookId()).isEqualTo("test-hook-0000000000000000000000000000000000000001");
		workflows.delete(first.id());

		fileImport.afterSingletonsInstantiated();

		assertThat(store.findByName("first")).isEmpty();
		assertThat(store.all()).extracting(Workflow::name).containsExactly("second");
	}

	@Test
	void eventsStoredBeforeTheImportStillCountAsSeen() {
		jdbc.sql("delete from imported_workflow where name = 'second'").update();
		jdbc.sql("delete from workflow where name = 'second'").update();
		jdbc.sql("insert into webhook_event (workflow, event_id, body, owner_id) values ('second', 'evt_old', ''::bytea, (select id from app_user where owner))")
				.update();

		fileImport.afterSingletonsInstantiated();

		var second = store.findByName("second").orElseThrow();
		assertThat(jdbc.sql("select workflow_id from webhook_event where event_id = 'evt_old'")
				.query(Long.class).single()).isEqualTo(second.id());
	}
}
