package com.example.flowstate.webhook;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The one sample event each workflow keeps for the editor. */
@Repository
public class Samples {

	/** @param listeningUntil null unless waiting for an event right now */
	public record Sample(byte[] body, Instant receivedAt, Instant listeningUntil, String event) {
	}

	/** Long enough to go and trigger something in the other app. */
	private static final Duration LISTEN_FOR = Duration.ofMinutes(5);

	private final JdbcClient jdbc;

	Samples(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** The next event to reach the hook becomes the sample, even if the workflow is switched off. */
	public void listen(long workflowId) {
		jdbc.sql("""
				insert into workflow_sample (workflow_id, listening_until) values (?, now() + make_interval(secs => ?))
				on conflict (workflow_id) do update set listening_until = excluded.listening_until""")
				.params(workflowId, LISTEN_FOR.toSeconds())
				.update();
	}

	public void stopListening(long workflowId) {
		jdbc.sql("update workflow_sample set listening_until = null where workflow_id = ?").param(workflowId).update();
	}

	public void save(long workflowId, byte[] body, String event) {
		jdbc.sql("""
				insert into workflow_sample (workflow_id, body, kind, received_at) values (?, ?, ?, now())
				on conflict (workflow_id) do update
					set body = excluded.body, kind = excluded.kind, received_at = excluded.received_at, listening_until = null""")
				.params(workflowId, body, event)
				.update();
	}

	public Optional<Sample> find(long workflowId) {
		return jdbc.sql("""
				select body, kind, received_at, case when listening_until > now() then listening_until end as listening_until
				from workflow_sample where workflow_id = ?""")
				.param(workflowId)
				.query((row, n) -> new Sample(row.getBytes("body"),
						instant(row.getObject("received_at", OffsetDateTime.class)),
						instant(row.getObject("listening_until", OffsetDateTime.class)), row.getString("kind")))
				.optional();
	}

	boolean isListening(long workflowId) {
		return find(workflowId).map(Sample::listeningUntil).isPresent();
	}

	/** Keeps the event if the editor is waiting for one. */
	boolean capture(long workflowId, byte[] body, String event) {
		return jdbc.sql("""
				update workflow_sample set body = ?, kind = ?, received_at = now(), listening_until = null
				where workflow_id = ? and listening_until > now()""")
				.params(body, event, workflowId)
				.update() == 1;
	}

	private static Instant instant(OffsetDateTime value) {
		return value == null ? null : value.toInstant();
	}
}
