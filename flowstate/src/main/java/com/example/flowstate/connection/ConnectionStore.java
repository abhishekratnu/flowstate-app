package com.example.flowstate.connection;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Connections in the database. What it holds of the credentials is encrypted. */
@Repository
public class ConnectionStore {

	static final String CONNECTED = "connected";
	static final String RECONNECT_NEEDED = "reconnect_needed";

	/** @param hosts separated by spaces; null, like the header and prefix, if the app has its own */
	record Row(long id, String app, String name, String status, byte[] credentials, Instant expiresAt, String hosts,
			String header, String prefix, Instant createdAt) {
		boolean isBroken() {
			return status.equals(RECONNECT_NEEDED);
		}
	}

	/** @param connectionId the one to reconnect, or null for a new one */
	record Pending(String app, String name, Long connectionId, byte[] verifier, String redirectUri) {
	}

	private static final String SELECT = """
			select id, app, name, status, credentials, expires_at, hosts, header, prefix, created_at
			from connection""";

	private final JdbcClient jdbc;

	ConnectionStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	List<Row> all() {
		return jdbc.sql(SELECT + " order by name").query(this::row).list();
	}

	Optional<Row> find(long id) {
		return jdbc.sql(SELECT + " where id = ?").param(id).query(this::row).optional();
	}

	Optional<Row> find(String name) {
		return jdbc.sql(SELECT + " where name = ?").param(name).query(this::row).optional();
	}

	/** Needs a transaction. Nobody else can change it, or renew its token, until that ends. */
	Optional<Row> lock(String name) {
		return jdbc.sql(SELECT + " where name = ? for update").param(name).query(this::row).optional();
	}

	/**
	 * Whether a run held by these has a reason to go on: one works again, or is gone. Needs a transaction.
	 * Waits for a reconnect that is under way, and makes a later one wait, so that neither misses the other.
	 */
	public boolean anyReady(Collection<String> names) {
		var broken = jdbc.sql("select name, status from connection where name in (:names) order by id for share")
				.param("names", names)
				.query((row, n) -> row.getString("status").equals(RECONNECT_NEEDED) ? row.getString("name") : "")
				.list();
		return !broken.containsAll(names);
	}

	/** Taken before the row is written, as the encryption is bound to it. */
	long nextId() {
		return jdbc.sql("select nextval(pg_get_serial_sequence('connection', 'id'))").query(Long.class).single();
	}

	void insert(Row row) {
		jdbc.sql("""
				insert into connection (id, app, name, credentials, expires_at, hosts, header, prefix)
				values (?, ?, ?, ?, ?, ?, ?, ?)""")
				.params(row.id(), row.app(), row.name(), row.credentials(), utc(row.expiresAt()), row.hosts(),
						row.header(), row.prefix())
				.update();
	}

	boolean replaceCredentials(long id, byte[] credentials, Instant expiresAt) {
		return jdbc.sql("""
				update connection set credentials = ?, expires_at = ?, status = 'connected', updated_at = now()
				where id = ?""")
				.params(credentials, utc(expiresAt), id)
				.update() == 1;
	}

	void markBroken(long id) {
		jdbc.sql("update connection set status = 'reconnect_needed', updated_at = now() where id = ?")
				.param(id)
				.update();
	}

	boolean delete(long id) {
		return jdbc.sql("delete from connection where id = ?").param(id).update() == 1;
	}

	void savePending(byte[] stateHash, Pending pending, Instant expiresAt) {
		jdbc.sql("delete from oauth_state where expires_at < now()").update();
		jdbc.sql("""
				insert into oauth_state (state_hash, app, name, connection_id, verifier, redirect_uri, expires_at)
				values (?, ?, ?, ?, ?, ?, ?)""")
				.params(stateHash, pending.app(), pending.name(), pending.connectionId(), pending.verifier(),
						pending.redirectUri(), utc(expiresAt))
				.update();
	}

	/** Can only be had once, even by two requests at the same moment. */
	Optional<Pending> takePending(byte[] stateHash) {
		return jdbc.sql("""
				with taken as (delete from oauth_state where state_hash = ? returning *)
				select * from taken where expires_at > now()""")
				.param(stateHash)
				.query((row, n) -> new Pending(row.getString("app"), row.getString("name"),
						row.getObject("connection_id", Long.class), row.getBytes("verifier"),
						row.getString("redirect_uri")))
				.optional();
	}

	private Row row(ResultSet row, int n) throws SQLException {
		return new Row(row.getLong("id"), row.getString("app"), row.getString("name"), row.getString("status"),
				row.getBytes("credentials"), instant(row, "expires_at"), row.getString("hosts"),
				row.getString("header"), row.getString("prefix"), instant(row, "created_at"));
	}

	private static OffsetDateTime utc(Instant time) {
		return time == null ? null : time.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet row, String column) throws SQLException {
		var value = row.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}
}
