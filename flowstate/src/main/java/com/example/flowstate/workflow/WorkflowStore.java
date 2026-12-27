package com.example.flowstate.workflow;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/** Workflows and their versions in the database. */
@Repository
public class WorkflowStore {

	public record Version(int version, Instant savedAt) {
	}

	/** What a version holds. */
	record Definition(String name, String connector, String secretEnv, Graph graph, Long onFailure, Trigger trigger) {
	}

	private static final String SELECT = """
			select w.id, w.name, w.hook_id, w.enabled, w.version, v.definition::text as definition
			from workflow w join workflow_version v on v.workflow_id = w.id and v.version = w.version""";

	private final JdbcClient jdbc;
	private final JsonMapper json;

	WorkflowStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public List<Workflow> all() {
		return jdbc.sql(SELECT + " order by w.name").query(this::workflow).list();
	}

	public Optional<Workflow> find(long id) {
		return jdbc.sql(SELECT + " where w.id = ?").param(id).query(this::workflow).optional();
	}

	/** Needs a transaction. */
	Optional<Workflow> lock(long id) {
		return jdbc.sql(SELECT + " where w.id = ? for update of w").param(id).query(this::workflow).optional();
	}

	public Optional<Workflow> findByName(String name) {
		return jdbc.sql(SELECT + " where w.name = ?").param(name).query(this::workflow).optional();
	}

	public Optional<Workflow> findByHookId(String hookId) {
		return jdbc.sql(SELECT + " where w.hook_id = ?").param(hookId).query(this::workflow).optional();
	}

	/** Newest first. */
	public List<Version> versions(long id) {
		return jdbc.sql("select version, created_at from workflow_version where workflow_id = ? order by version desc")
				.param(id)
				.query((row, n) -> new Version(row.getInt("version"),
						row.getObject("created_at", OffsetDateTime.class).toInstant()))
				.list();
	}

	public Optional<Workflow> findVersion(long id, int version) {
		return jdbc.sql("""
				select w.id, v.definition ->> 'name' as name, w.hook_id, w.enabled, v.version,
					v.definition::text as definition
				from workflow w join workflow_version v on v.workflow_id = w.id
				where w.id = ? and v.version = ?""")
				.params(id, version)
				.query(this::workflow)
				.optional();
	}

	/** Needs a transaction, as the two writes belong together. */
	long insert(String hookId, boolean enabled, Definition definition) {
		var id = jdbc.sql("insert into workflow (name, hook_id, enabled, version) values (?, ?, ?, 1) returning id")
				.params(definition.name(), hookId, enabled)
				.query(Long.class)
				.single();
		insertVersion(id, 1, definition);
		return id;
	}

	/**
	 * Needs a transaction.
	 *
	 * @return false if the workflow is no longer at {@code from}
	 */
	boolean update(long id, int from, Definition definition) {
		var updated = jdbc.sql("""
				update workflow set name = ?, version = version + 1, updated_at = now()
				where id = ? and version = ?""")
				.params(definition.name(), id, from)
				.update();
		if (updated == 0) {
			return false;
		}
		insertVersion(id, from + 1, definition);
		return true;
	}

	boolean setEnabled(long id, boolean enabled) {
		return jdbc.sql("update workflow set enabled = ?, updated_at = now() where id = ?")
				.params(enabled, id)
				.update() == 1;
	}

	/** Takes a workflow that is going away out of the definitions that start it on failure. */
	void forgetFailureWorkflow(long id) {
		jdbc.sql("""
				update workflow_version set definition = definition - 'onFailure'
				where definition ->> 'onFailure' = ?""")
				.param(Long.toString(id))
				.update();
	}

	/** Whether another workflow is reached at this address, by its trigger or by a wait. */
	boolean addressUsedElsewhere(String address, long workflowId) {
		return jdbc.sql("""
				select exists (select 1 from workflow where hook_id = ? and id <> ?)
					or exists (select 1 from workflow
						join workflow_version version
							on version.workflow_id = workflow.id and version.version = workflow.version
						cross join jsonb_array_elements(version.definition -> 'graph' -> 'nodes') node
						where workflow.id <> ? and node -> 'config' ->> 'address' = ?)""")
				.params(address, workflowId, workflowId, address)
				.query(Boolean.class)
				.single();
	}

	boolean delete(long id) {
		return jdbc.sql("delete from workflow where id = ?").param(id).update() == 1;
	}

	/** @return false if the name was taken from the file before */
	boolean markImported(String name) {
		return jdbc.sql("insert into imported_workflow (name) values (?) on conflict do nothing")
				.param(name)
				.update() == 1;
	}

	/** Events accepted while workflows lived only in the file were kept under their name. */
	void adoptEvents(long id, String name) {
		jdbc.sql("update webhook_event set workflow_id = ? where workflow = ? and workflow_id is null")
				.params(id, name)
				.update();
	}

	private void insertVersion(long id, int version, Definition definition) {
		jdbc.sql("insert into workflow_version (workflow_id, version, definition) values (?, ?, ?::jsonb)")
				.params(id, version, json.writeValueAsString(definition))
				.update();
	}

	private Workflow workflow(ResultSet row, int n) throws SQLException {
		var definition = json.readValue(row.getString("definition"), Definition.class);
		return new Workflow(row.getLong("id"), row.getString("name"), row.getString("hook_id"), definition.connector(),
				definition.secretEnv(), row.getBoolean("enabled"), row.getInt("version"), definition.graph(), definition.onFailure(),
				definition.trigger());
	}
}
