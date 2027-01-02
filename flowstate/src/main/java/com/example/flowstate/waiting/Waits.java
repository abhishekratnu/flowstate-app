package com.example.flowstate.waiting;

import com.example.flowstate.user.CurrentUser;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.flowstate.engine.Await;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs waiting for events. Whatever touches the waits of one address takes that address's lock first,
 * so that an event arriving and a run starting to wait cannot miss each other, and a wait takes exactly
 * one exit. Times are the database's.
 */
@Service
public class Waits {

	/** How the run of a test is told apart: a webhook's event ID cannot hold a '.'. */
	public static final String TEST_RUN = "test-run.";
	private static final Duration LONGEST_IN_A_TEST = Duration.ofMinutes(5);
	private static final Pattern NUMBER = Pattern.compile("\\d{1,4}");

	/** Where events for a wait are verified. */
	public record Hook(String connector, String secretEnv, long owner) {
	}

	/** The exit a finished wait takes, and what the step gives. */
	public record Resolution(String port, Map<String, Object> output) {
	}

	private record Row(String address, String field, String expected, Long event, String outcome, boolean due) {
	}

	private final JdbcClient jdbc;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;
	private final CurrentUser user;

	Waits(JdbcClient jdbc, ApplicationEventPublisher events, JsonMapper json, CurrentUser user) {
		this.user = user;
		this.jdbc = jdbc;
		this.events = events;
		this.json = json;
	}

	/**
	 * Starts waiting, or finds the wait already started. An event that came after the run began counts.
	 *
	 * @return the deadline
	 */
	@Transactional
	public Instant register(long runId, String nodeId, Await await) {
		lock(await.address());
		var test = jdbc.sql("""
				select event.event_id from run join webhook_event event on event.id = run.event_id where run.id = ?""")
				.param(runId).query(String.class).single().startsWith(TEST_RUN);
		var timeout = test && await.timeout().compareTo(LONGEST_IN_A_TEST) > 0 ? LONGEST_IN_A_TEST : await.timeout();
		var connector = jdbc.sql("""
				select version.definition ->> 'connector' from run
				join webhook_event event on event.id = run.event_id
				join workflow on workflow.id = event.workflow_id
				join workflow_version version
					on version.workflow_id = workflow.id and version.version = workflow.version
				where run.id = ?""")
				.param(runId).query(String.class).optional().orElse("generic");
		jdbc.sql("""
				insert into run_wait (run_id, node_id, address, secret_env, connector, field, expected, deadline)
				values (?, ?, ?, ?, ?, ?, ?, now() + make_interval(secs => ?))
				on conflict (run_id, node_id) do nothing""")
				.params(runId, nodeId, await.address(), await.secretEnv(), connector, await.field(), await.value(),
						timeout.toMillis() / 1000.0)
				.update();
		var row = row(runId, nodeId);
		if (row.outcome() == null && row.event() == null) {
			jdbc.sql("""
					select event.id, event.body from wait_event event, run_wait wait, run
					where wait.run_id = ? and wait.node_id = ? and run.id = wait.run_id and event.address = wait.address
						and event.received_at >= run.created_at and event.received_at <= wait.deadline
					order by event.received_at, event.id""")
					.params(runId, nodeId)
					.query((found, n) -> Map.entry(found.getLong("id"), found.getBytes("body")))
					.list().stream()
					.filter(event -> matches(event.getValue(), row.field(), row.expected()))
					.findFirst()
					.ifPresent(event -> arrived(runId, nodeId, event.getKey()));
		}
		return jdbc.sql("select deadline from run_wait where run_id = ? and node_id = ?")
				.params(runId, nodeId).query(OffsetDateTime.class).single().toInstant();
	}

	/** @return the exit to take, or empty while the run is still to wait. The same every time once given. */
	@Transactional
	public Optional<Resolution> resolve(long runId, String nodeId) {
		lock(row(runId, nodeId).address());
		var row = row(runId, nodeId);
		var outcome = row.outcome();
		if (outcome == null) {
			// an event that arrived in time wins, however late this is looked at
			outcome = row.event() != null ? "received" : row.due() ? "timeout" : null;
			if (outcome == null) {
				return Optional.empty();
			}
			jdbc.sql("update run_wait set outcome = ? where run_id = ? and node_id = ?")
					.params(outcome, runId, nodeId).update();
		}
		var output = new LinkedHashMap<String, Object>();
		output.put("received", outcome.equals("received"));
		if (outcome.equals("received") && row.event() != null) {
			jdbc.sql("select body, received_at from wait_event where id = ?").param(row.event())
					.query(found -> {
						output.put("body", parse(found.getBytes("body")));
						output.put("receivedAt",
								found.getObject("received_at", OffsetDateTime.class).toInstant().toString());
					});
		}
		return Optional.of(new Resolution(outcome, output));
	}

	/**
	 * Stores a verified event, once, and wakes every run it matches. The job may be in a worker's hands,
	 * which then looks again before putting it away: see {@link #hasArrived}.
	 */
	@Transactional
	public void receive(String address, String eventId, byte[] body) {
		lock(address);
		var event = jdbc.sql("""
				insert into wait_event (address, event_id, body, owner_id) values (?, ?, ?, ?)
				on conflict (address, event_id) do nothing
				returning id""")
				.params(address, eventId, body, user.find().orElse(null))
				.query(Long.class)
				.optional();
		if (event.isEmpty()) {
			return;
		}
		record Open(long run, String node, String field, String expected) {
		}
		var open = jdbc.sql("""
				select run_id, node_id, field, expected from run_wait
				where address = ? and outcome is null and event_ref is null and deadline >= now()
				order by run_id""")
				.param(address)
				.query((found, n) -> new Open(found.getLong("run_id"), found.getString("node_id"),
						found.getString("field"), found.getString("expected")))
				.list();
		for (var wait : open) {
			if (!matches(body, wait.field(), wait.expected())) {
				continue;
			}
			var runEvent = jdbc.sql("select event_id from run where id = ? for no key update").param(wait.run())
					.query(Long.class).single();
			arrived(wait.run(), wait.node(), event.get());
			events.publishEvent(new WaitArrived(runEvent));
		}
	}

	/**
	 * Whether an event has arrived that the run has not acted on. Locks the run until the caller's
	 * transaction ends.
	 */
	public boolean hasArrived(long runEventId) {
		var run = jdbc.sql("select id from run where event_id = ? for no key update").param(runEventId)
				.query(Long.class).optional();
		return run.isPresent() && jdbc.sql("""
				select exists (select 1 from run_wait where run_id = ? and outcome is null and event_ref is not null)""")
				.param(run.get()).query(Boolean.class).single();
	}

	/** The hook of an address some workflow has, or some run still waits on. */
	public Optional<Hook> hook(String address) {
		return jdbc.sql("""
				select waiting.connector, waiting.secret_env, event.owner_id from run_wait waiting
				join run on run.id = waiting.run_id
				join webhook_event event on event.id = run.event_id
				where waiting.address = ? and waiting.outcome is null
				union all
				select coalesce(version.definition ->> 'connector', 'generic'), node -> 'config' ->> 'secret-env',
					workflow.owner_id
				from workflow
				join workflow_version version
					on version.workflow_id = workflow.id and version.version = workflow.version
				cross join jsonb_array_elements(version.definition -> 'graph' -> 'nodes') node
				where node ->> 'type' = 'wait' and node -> 'config' ->> 'address' = ?
				limit 1""")
				.params(address, address)
				.query((found, n) -> new Hook(found.getString(1), found.getString(2), found.getLong(3)))
				.optional();
	}

	/** The last event that reached an address. */
	public Optional<byte[]> latest(String address) {
		// only of an address one's own workflow has: a draft can name any
		return jdbc.sql("""
				select body from wait_event where address = ? and exists (select 1 from workflow
					join workflow_version version
						on version.workflow_id = workflow.id and version.version = workflow.version
					cross join jsonb_array_elements(version.definition -> 'graph' -> 'nodes') node
					where workflow.owner_id = ? and node -> 'config' ->> 'address' = wait_event.address)
				order by received_at desc, id desc limit 1""")
				.params(address, user.id())
				.query((found, n) -> found.getBytes(1))
				.optional();
	}

	/**
	 * Whether the field of an event, such as {@code data.order_id} or {@code items.0.id}, is the value.
	 * Numbers and booleans are compared as they are written.
	 */
	public boolean matches(byte[] body, String field, String expected) {
		Object at = parse(body);
		for (var part : field.split("\\.")) {
			if (at instanceof Map<?, ?> map) {
				at = map.get(part);
			}
			else if (at instanceof List<?> list && NUMBER.matcher(part).matches()
					&& Integer.parseInt(part) < list.size()) {
				at = list.get(Integer.parseInt(part));
			}
			else {
				return false;
			}
		}
		return (at instanceof String || at instanceof Number || at instanceof Boolean)
				&& Objects.equals(at.toString(), expected);
	}

	private Object parse(byte[] body) {
		try {
			var value = json.readValue(body, Object.class);
			return value == null ? "" : value;
		}
		catch (JacksonException e) {
			return new String(body, StandardCharsets.UTF_8);
		}
	}

	private void arrived(long runId, String nodeId, long event) {
		jdbc.sql("""
				update run_wait set event_ref = ?
				where run_id = ? and node_id = ? and event_ref is null and outcome is null""")
				.params(event, runId, nodeId)
				.update();
	}

	private Row row(long runId, String nodeId) {
		return jdbc.sql("""
				select address, field, expected, event_ref, outcome, deadline <= now() as due
				from run_wait where run_id = ? and node_id = ?""")
				.params(runId, nodeId)
				.query((found, n) -> new Row(found.getString("address"), found.getString("field"),
						found.getString("expected"), found.getObject("event_ref", Long.class),
						found.getString("outcome"), found.getBoolean("due")))
				.single();
	}

	/** Until the transaction ends. */
	private void lock(String address) {
		jdbc.sql("select pg_advisory_xact_lock(hashtextextended(?, 0))").param(address).query((found, n) -> 0).single();
	}
}
