package com.example.flowstate.connection;

import com.example.flowstate.user.CurrentUser;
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
	private final CurrentUser user;

	ConnectionStore(JdbcClient jdbc, CurrentUser user) {
		this.user = user;
		this.jdbc = jdbc;
	}

	List<Row> all() {
		return jdbc.sql(SELECT + " where owner_id = ? order by name").param(user.id()).query(this::row).list();
	}

	Optional<Row> find(long id) {
		return jdbc.sql(SELECT + " where id = ? and owner_id = ?").params(id, user.id()).query(this::row).optional();
	}

	Optional<Row> find(String name) {
		return jdbc.sql(SELECT + " where name = ? and owner_id = ?").params(name, user.id()).query(this::row).optional();
	}

	/** Needs a transaction. Nobody else can change it, or renew its token, until that ends. */
	Optional<Row> lock(String name) {
		return jdbc.sql(SELECT + " where name = ? and owner_id = ? for update").params(name, user.id()).query(this::row)
				.optional();
	}

	/**
	 * Whether a run held by these has a reason to go on: one works again, or is gone. Needs a transaction.
	 * Waits for a reconnect that is under way, and makes a later one wait, so that neither misses the other.
	 */
	public boolean anyReady(Collection<String> names) {
		var broken = jdbc.sql("select name, status from connection where name in (:names) and owner_id = :owner order by id for share")
				.param("names", names)
				.param("owner", user.id())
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
				insert into connection (id, app, name, credentials, expires_at, hosts, header, prefix, owner_id)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
				.params(row.id(), row.app(), row.name(), row.credentials(), utc(row.expiresAt()), row.hosts(),
						row.header(), row.prefix(), user.id())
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
		return jdbc.sql("delete from connection where id = ? and owner_id = ?").params(id, user.id()).update() == 1;
	}

	void savePending(byte[] stateHash, Pending pending, Instant expiresAt) {
		jdbc.sql("delete from oauth_state where expires_at < now()").update();
		jdbc.sql("""
				insert into oauth_state (state_hash, app, name, connection_id, verifier, redirect_uri, expires_at, owner_id)
				values (?, ?, ?, ?, ?, ?, ?, ?)""")
				.params(stateHash, pending.app(), pending.name(), pending.connectionId(), pending.verifier(),
						pending.redirectUri(), utc(expiresAt), user.id())
				.update();
	}

	/** Can only be had once, even by two requests at the same moment. */
	Optional<Pending> takePending(byte[] stateHash) {
		return jdbc.sql("""
				with taken as (delete from oauth_state where state_hash = ? and owner_id = ? returning *)
				select * from taken where expires_at > now()""")
				.params(stateHash, user.id())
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
