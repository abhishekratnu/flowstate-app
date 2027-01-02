package com.example.flowstate.installation;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.example.flowstate.user.CurrentUser;

/** Which installations of an app are whose. */
@Repository
public class InstallationStore {

	public record Row(long id, String app, String externalId, String account, boolean suspended, Instant createdAt) {
	}

	private final JdbcClient jdbc;
	private final CurrentUser user;

	InstallationStore(JdbcClient jdbc, CurrentUser user) {
		this.jdbc = jdbc;
		this.user = user;
	}

	/** The signed-in user's. */
	public List<Row> all() {
		return jdbc.sql("""
				select id, app, external_id, account, suspended, created_at from app_installation
				where owner_id = ? order by app, account""")
				.param(user.id())
				.query((row, n) -> new Row(row.getLong("id"), row.getString("app"), row.getString("external_id"),
						row.getString("account"), row.getBoolean("suspended"),
						row.getObject("created_at", OffsetDateTime.class).toInstant()))
				.list();
	}

	public void save(String app, String externalId, String account) {
		jdbc.sql("""
				insert into app_installation (owner_id, app, external_id, account) values (?, ?, ?, ?)
				on conflict (owner_id, app, external_id) do update set account = excluded.account""")
				.params(user.id(), app, externalId, account)
				.update();
	}

	boolean delete(long id) {
		return jdbc.sql("delete from app_installation where id = ? and owner_id = ?").params(id, user.id())
				.update() == 1;
	}

	/** Whoever has it connected: an event names the installation, not a user. */
	public List<Long> owners(String app, String externalId) {
		return jdbc.sql("""
				select owner_id from app_installation where app = ? and external_id = ? and not suspended
				order by owner_id""")
				.params(app, externalId)
				.query(Long.class)
				.list();
	}

	public void remove(String app, String externalId) {
		jdbc.sql("delete from app_installation where app = ? and external_id = ?").params(app, externalId).update();
	}

	public void suspend(String app, String externalId, boolean suspended) {
		jdbc.sql("update app_installation set suspended = ? where app = ? and external_id = ?")
				.params(suspended, app, externalId)
				.update();
	}

	void saveState(byte[] stateHash, String app, boolean afterSetup, Instant expiresAt) {
		jdbc.sql("delete from install_state where expires_at < now()").update();
		jdbc.sql("insert into install_state (state_hash, owner_id, app, after_setup, expires_at) values (?, ?, ?, ?, ?)")
				.params(stateHash, user.id(), app, afterSetup, expiresAt.atOffset(ZoneOffset.UTC))
				.update();
	}

	/**
	 * Can be had once, and only by who began it.
	 *
	 * @return whether the sign-in followed an installation
	 */
	Optional<Boolean> takeState(byte[] stateHash, String app) {
		return jdbc.sql("""
				delete from install_state where state_hash = ? and owner_id = ? and app = ? and expires_at > now()
				returning after_setup""")
				.params(stateHash, user.id(), app)
				.query(Boolean.class)
				.optional();
	}
}
