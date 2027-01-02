package com.example.flowstate.engine;

import com.example.flowstate.user.CurrentUser;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.example.flowstate.expression.Template;
import com.example.flowstate.workflow.Graph;

import tools.jackson.databind.json.JsonMapper;

/** Run history. Each call saves on its own unless the caller has a transaction. */
@Repository
public class RunStore {

	public record Run(long id, long eventId, Long workflowId, String workflow, Graph graph, String status,
			Instant createdAt, Instant finishedAt) {
	}

	/** @param item the loop item it worked on, or -1 outside a loop */
	public record StepRun(String nodeId, int item, String type, String status, int attempts, String output,
			String error, Instant startedAt, Instant finishedAt) {
	}

	private static final String SELECT_RUN = """
			select id, event_id, workflow, graph::text as graph, status, created_at, finished_at,
				(select workflow_id from webhook_event where webhook_event.id = run.event_id) as workflow_id
			from run""";
	private static final String OWN = " event_id in (select id from webhook_event where owner_id = ?)";

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final CurrentUser user;

	RunStore(JdbcClient jdbc, JsonMapper json, CurrentUser user) {
		this.user = user;
		this.jdbc = jdbc;
		this.json = json;
	}

	/** @return the ID of the run, or empty if the event already has one */
	public Optional<Long> create(long eventId, String workflow, Graph graph) {
		return jdbc.sql("""
				insert into run (event_id, workflow, graph) values (?, ?, ?::jsonb)
				on conflict (event_id) do nothing
				returning id""")
				.params(eventId, workflow, json.writeValueAsString(graph))
				.query(Long.class)
				.optional();
	}

	public Optional<Run> find(long runId) {
		return jdbc.sql(SELECT_RUN + " where id = ? and" + OWN).params(runId, user.id()).query(this::run).optional();
	}

	Optional<Run> findByEvent(long eventId) {
		return jdbc.sql(SELECT_RUN + " where event_id = ?").param(eventId).query(this::run).optional();
	}

	/** Newest first. */
	public List<Run> latest(int limit) {
		return jdbc.sql(SELECT_RUN + " where" + OWN + " order by id desc limit ?").params(user.id(), limit)
				.query(this::run).list();
	}

	/** Newest first, whatever the workflow was called at the time. */
	public List<Run> latestOf(long workflowId, int limit) {
		var ofWorkflow = " where event_id in (select id from webhook_event where workflow_id = ?)";
		return jdbc.sql(SELECT_RUN + ofWorkflow + " and" + OWN + " order by id desc limit ?")
				.params(workflowId, user.id(), limit)
				.query(this::run)
				.list();
	}

	/** In the order the steps were first started. */
	public List<StepRun> steps(long runId) {
		return jdbc.sql("""
				select node_id, item, type, status, attempts, output::text as output, error, started_at, finished_at
				from run_step where run_id = ? order by started_at, item, node_id""")
				.param(runId)
				.query((row, n) -> new StepRun(row.getString("node_id"), row.getInt("item"), row.getString("type"),
						row.getString("status"), row.getInt("attempts"), row.getString("output"),
						row.getString("error"), instant(row, "started_at"), instant(row, "finished_at")))
				.list();
	}

	/** What kind of event started the run, or null. */
	String triggerKind(long eventId) {
		return jdbc.sql("select kind from webhook_event where id = ?").param(eventId)
				.query((row, n) -> Optional.ofNullable(row.getString("kind"))).single().orElse(null);
	}

	/** The body of the event that started the run. */
	public byte[] triggerBody(long eventId) {
		return jdbc.sql("select body from webhook_event where id = ?").param(eventId).query(byte[].class).single();
	}

	/** Whom the work on an event is done for, or empty if it is gone. */
	Optional<Long> ownerOfEvent(long eventId) {
		return jdbc.sql("select owner_id from webhook_event where id = ?").param(eventId).query(Long.class).optional();
	}

	/** Whom the work on a run is done for, or empty if it is gone. */
	public Optional<Long> ownerOfRun(long runId) {
		return jdbc.sql("""
				select event.owner_id from run join webhook_event event on event.id = run.event_id where run.id = ?""")
				.param(runId).query(Long.class).optional();
	}

	Optional<String> eventWorkflow(long eventId) {
		return jdbc.sql("select workflow from webhook_event where id = ?").param(eventId)
				.query(String.class).optional();
	}

	void setStatus(long runId, String status) {
		jdbc.sql("""
				update run set status = ?,
					finished_at = case when ? in ('succeeded', 'parked') then now() end
				where id = ?""")
				.params(status, status, runId)
				.update();
	}

	public Optional<Boolean> isFailureHandler(long runId) {
		return jdbc.sql("select failure_handler from run where id = ?").param(runId).query(Boolean.class).optional();
	}

	public void markFailureHandler(long runId) {
		jdbc.sql("update run set failure_handler = true where id = ?").param(runId).update();
	}

	record StepKey(String nodeId, int item) {
	}

	/** Where a step stands. {@code resumeAt} is set while it is waiting, or due to be tried again. */
	record Progress(String status, int attempts, boolean stops, String port, boolean handled, Instant resumeAt,
			String output, String error) {
	}

	/** For the steps started so far. */
	Map<StepKey, Progress> progress(long runId) {
		var progress = new HashMap<StepKey, Progress>();
		jdbc.sql("""
				select node_id, item, status, attempts, stops, port, handled, resume_at, output::text as output, error
				from run_step where run_id = ?""")
				.param(runId)
				.query(row -> {
					progress.put(new StepKey(row.getString("node_id"), row.getInt("item")),
							new Progress(row.getString("status"), row.getInt("attempts"), row.getBoolean("stops"),
									row.getString("port"), row.getBoolean("handled"), instant(row, "resume_at"),
									row.getString("output"), row.getString("error")));
				});
		return progress;
	}

	/** @return how many times this node has now been started */
	int startStep(long runId, Graph.Node node, int item) {
		return jdbc.sql("""
				insert into run_step (run_id, node_id, item, type, status, attempts) values (?, ?, ?, ?, 'running', 1)
				on conflict (run_id, node_id, item) do update
					set status = 'running', attempts = run_step.attempts + 1, error = null, finished_at = null,
						resume_at = null, paused_by = null
				returning attempts""")
				.params(runId, node.id(), item, node.type())
				.query(Integer.class)
				.single();
	}

	/** @param undoConnection the connection an undo of this step will use, or null */
	void stepSucceeded(long runId, String nodeId, int item, Object output, boolean stops, String port,
			String undoConnection) {
		jdbc.sql("""
				update run_step set status = 'succeeded', output = ?::jsonb, stops = ?, port = ?, finished_at = now(),
					done_order = nextval('run_step_done'),
					-- the one there is now: another made later under the same name is not it
					undo_connection = (select id from connection where name = ? and owner_id = ?)
				where run_id = ? and node_id = ? and item = ?""")
				.params(toJson(output), stops, port, undoConnection, user.id(), runId, nodeId, item)
				.update();
	}

	void stepWaiting(long runId, String nodeId, int item, Object output, Instant resumeAt) {
		jdbc.sql("""
				update run_step set status = 'waiting', output = ?::jsonb, resume_at = ?
				where run_id = ? and node_id = ? and item = ?""")
				.params(toJson(output), resumeAt.atOffset(ZoneOffset.UTC), runId, nodeId, item)
				.update();
	}

	/** Not a failure: the attempt that has just been counted is taken back. */
	void stepPaused(long runId, String nodeId, int item, String error, String connection) {
		jdbc.sql("""
				update run_step set status = 'paused', error = ?, paused_by = ?, attempts = attempts - 1
				where run_id = ? and node_id = ? and item = ?""")
				.params(error, connection, runId, nodeId, item)
				.update();
	}

	/** @param paused whether nothing else in the run is going on, so that it has no job */
	record Held(long eventId, boolean paused) {
	}

	/** Every run with a step held by this connection. Those that are paused are queued. */
	List<Held> releaseHeldBy(String connection) {
		var runs = " id in (select run_id from run_step where status = 'paused' and paused_by = ?) and" + OWN;
		var paused = jdbc.sql("update run set status = 'queued' where status = 'paused' and" + runs + " returning event_id")
				.params(connection, user.id())
				.query((row, n) -> new Held(row.getLong("event_id"), true))
				.list();
		var others = jdbc.sql("select event_id from run where status in ('running', 'waiting', 'retrying') and" + runs)
				.params(connection, user.id())
				.query((row, n) -> new Held(row.getLong("event_id"), false))
				.list();
		return Stream.concat(paused.stream(), others.stream()).toList();
	}

	void waitOver(long runId, String nodeId, int item) {
		jdbc.sql("""
				update run_step set status = 'succeeded', resume_at = null, finished_at = now()
				where run_id = ? and node_id = ? and item = ?""")
				.params(runId, nodeId, item)
				.update();
	}

	/** Postgres cannot hold a NUL in JSON, and data from elsewhere may contain one. */
	private String toJson(Object output) {
		var clean = Template.mapStrings(output, text -> text.replace("\0", ""), text -> text.replace("\0", ""));
		return json.writeValueAsString(clean);
	}

	/**
	 * @param retryAt when to try again, or null if it will not be
	 * @param handled whether an error path takes over
	 */
	void stepFailed(long runId, String nodeId, int item, String error, Instant retryAt, boolean handled) {
		jdbc.sql("""
				update run_step set status = 'failed', error = ?, resume_at = ?, handled = ?, finished_at = now()
				where run_id = ? and node_id = ? and item = ?""")
				.params(error, retryAt == null ? null : retryAt.atOffset(ZoneOffset.UTC), handled, runId, nodeId, item)
				.update();
	}

	/** @return the event of the run, if it was parked and is now queued */
	Optional<Long> requeueParked(long runId) {
		// locked first, so that the look for an undo below sees one that was just asked for
		jdbc.sql("select id from run where id = ? for no key update").param(runId).query(Long.class).optional();
		var eventId = jdbc.sql("""
				update run set status = 'queued', finished_at = null
				where id = ? and status = 'parked' and not exists (select 1 from undo where undo.run_id = run.id)
					and event_id in (select id from webhook_event where owner_id = ?)
				returning event_id""")
				.params(runId, user.id())
				.query(Long.class)
				.optional();
		if (eventId.isPresent()) {
			jdbc.sql("""
					update run_step set attempts = 0, resume_at = null
					where (run_id = ? and status = 'failed' and not handled) or (run_id = ? and status = 'running')""")
					.params(runId, runId)
					.update();
		}
		return eventId;
	}

	private Run run(ResultSet row, int n) throws SQLException {
		return new Run(row.getLong("id"), row.getLong("event_id"), row.getObject("workflow_id", Long.class),
				row.getString("workflow"),
				json.readValue(row.getString("graph"), Graph.class), row.getString("status"),
				instant(row, "created_at"), instant(row, "finished_at"));
	}

	private static Instant instant(ResultSet row, String column) throws SQLException {
		var value = row.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}
}
