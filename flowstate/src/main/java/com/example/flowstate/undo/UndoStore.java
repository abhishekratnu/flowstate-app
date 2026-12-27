package com.example.flowstate.undo;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class UndoStore {

	record Action(long id, String node, int item, String status, String method, String url, String body, String note) {
	}

	record Entry(Instant at, String who, String what) {
	}

	record Head(String status, String requestedBy) {
	}

	private final JdbcClient jdbc;

	UndoStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	Optional<Head> find(long runId) {
		return jdbc.sql("select status, requested_by from undo where run_id = ?").param(runId)
				.query((row, n) -> new Head(row.getString("status"), row.getString("requested_by")))
				.optional();
	}

	/** Holds the undo until the transaction ends. */
	Optional<String> lock(long runId) {
		return jdbc.sql("select status from undo where run_id = ? for update").param(runId)
				.query(String.class).optional();
	}

	/** The status of the run, which cannot change until the transaction ends. */
	Optional<String> lockRun(long runId) {
		return jdbc.sql("select status from run where id = ? for no key update").param(runId)
				.query(String.class).optional();
	}

	void create(long runId, String who, List<UndoPlan.Item> items) {
		jdbc.sql("insert into undo (run_id, status, requested_by) values (?, 'queued', ?)").params(runId, who).update();
		for (int i = 0; i < items.size(); i++) {
			var item = items.get(i);
			jdbc.sql("""
					insert into undo_action (run_id, position, node_id, item, status, method, url, body, note)
					values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
					.params(runId, i, item.node(), item.item(), item.status(), item.method(), item.url(), item.body(),
							item.note())
					.update();
		}
	}

	List<Action> actions(long runId) {
		return jdbc.sql("""
				select id, node_id, item, status, method, url, body, note from undo_action
				where run_id = ? order by position""")
				.param(runId)
				.query((row, n) -> new Action(row.getLong("id"), row.getString("node_id"), row.getInt("item"),
						row.getString("status"), row.getString("method"), row.getString("url"), row.getString("body"),
						row.getString("note")))
				.list();
	}

	/** @return false if the action was not in that state, so someone else has dealt with it */
	boolean move(long runId, long actionId, String from, String to, String note) {
		return jdbc.sql("update undo_action set status = ?, note = ? where id = ? and run_id = ? and status = ?")
				.params(to, note, actionId, runId, from)
				.update() == 1;
	}

	void status(long runId, String status) {
		jdbc.sql("""
				update undo set status = ?, finished_at = case when ? in ('done', 'stopped') then now() end
				where run_id = ?""")
				.params(status, status, runId)
				.update();
	}

	void record(long runId, String who, String what) {
		jdbc.sql("insert into undo_record (run_id, who, what) values (?, ?, ?)").params(runId, who, what).update();
	}

	List<Entry> records(long runId) {
		return jdbc.sql("select at, who, what from undo_record where run_id = ? order by id")
				.param(runId)
				.query((row, n) -> new Entry(row.getObject("at", OffsetDateTime.class).toInstant(),
						row.getString("who"), row.getString("what")))
				.list();
	}
}
