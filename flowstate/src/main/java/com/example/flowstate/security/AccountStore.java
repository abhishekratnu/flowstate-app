package com.example.flowstate.security;

import java.time.Duration;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AccountStore {

	private final JdbcClient jdbc;

	AccountStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** The row of the owner named in the environment, made or renamed to match. */
	void keepOwner(String login) {
		if (jdbc.sql("update app_user set login = ? where owner").param(login).update() == 0) {
			jdbc.sql("insert into app_user (login, owner) values (?, true)").param(login).update();
		}
	}

	/** The password hash of anyone but the owner. */
	Optional<String> passwordHash(String login) {
		return jdbc.sql("select password_hash from app_user where login = ? and not owner")
				.param(login).query(String.class).optional();
	}

	/** Keeps the hash of a new link, unless one was sent to the address a moment ago. */
	boolean addToken(byte[] tokenHash, String email, Duration lasts, Duration apart) {
		jdbc.sql("delete from account_token where expires_at < now()").update();
		return jdbc.sql("""
				insert into account_token (token_hash, email, expires_at)
				select ?, ?, now() + make_interval(secs => ?)
				where not exists (select 1 from account_token
					where email = ? and created_at > now() - make_interval(secs => ?))""")
				.params(tokenHash, email, lasts.toSeconds(), email, apart.toSeconds())
				.update() == 1;
	}

	/** The address a link was sent to, if it can still be used. Using it takes it away. */
	Optional<String> useToken(byte[] tokenHash) {
		return jdbc.sql("delete from account_token where token_hash = ? and expires_at >= now() returning email")
				.param(tokenHash).query(String.class).optional();
	}

	/** Makes the account, or gives it a new password. Never the owner's. */
	void setPassword(String login, String hash) {
		jdbc.sql("""
				insert into app_user (login, password_hash) values (?, ?)
				on conflict (login) do update set password_hash = excluded.password_hash where not app_user.owner""")
				.params(login, hash)
				.update();
		jdbc.sql("delete from account_token where email = ?").param(login).update();
	}

	/** Anyone but the owner. */
	record Listed(String login, boolean suspended) {
	}

	java.util.List<Listed> others() {
		return jdbc.sql("select login, suspended from app_user where not owner order by login")
				.query((row, n) -> new Listed(row.getString(1), row.getBoolean(2)))
				.list();
	}

	boolean suspended(String login) {
		return jdbc.sql("select suspended from app_user where login = ?").param(login).query(Boolean.class)
				.optional().orElse(false);
	}

	void suspend(String login, boolean suspended) {
		jdbc.sql("update app_user set suspended = ? where login = ? and not owner").params(suspended, login).update();
	}

	void delete(String login) {
		jdbc.sql("delete from app_user where login = ? and not owner").param(login).update();
		jdbc.sql("delete from account_token where email = ?").param(login).update();
	}
}
