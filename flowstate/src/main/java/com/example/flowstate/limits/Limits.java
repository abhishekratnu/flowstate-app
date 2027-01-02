package com.example.flowstate.limits;

import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.example.flowstate.user.CurrentUser;

/** What one account may use. The owner, who runs the server, has no limits. */
@Component
public class Limits {

	private record Account(String login, boolean owner, boolean suspended) {
	}

	private final JdbcClient jdbc;
	private final CurrentUser user;
	private final int workflows;
	private final int eventsPerDay;
	private final long storageBytes;
	private final int emailsPerDay;
	private final int secrets;

	Limits(JdbcClient jdbc, CurrentUser user, @Value("${flowstate.limits.workflows}") int workflows,
			@Value("${flowstate.limits.events-per-day}") int eventsPerDay,
			@Value("${flowstate.limits.storage-bytes}") long storageBytes,
			@Value("${flowstate.limits.emails-per-day}") int emailsPerDay,
			@Value("${flowstate.limits.secrets}") int secrets) {
		this.jdbc = jdbc;
		this.user = user;
		this.workflows = workflows;
		this.eventsPerDay = eventsPerDay;
		this.storageBytes = storageBytes;
		this.emailsPerDay = emailsPerDay;
		this.secrets = secrets;
	}

	public boolean isOwner(long userId) {
		return account(userId).map(Account::owner).orElse(false);
	}

	public boolean unlimited(long userId) {
		return isOwner(userId);
	}

	public boolean suspended(long userId) {
		return account(userId).map(Account::suspended).orElse(false);
	}

	public int maxSecrets() {
		return secrets;
	}

	/** Only the owner may call addresses of the server's own network. */
	public boolean mayReachPrivateNetwork() {
		return user.find().map(this::isOwner).orElse(false);
	}

	public void requireRoomForWorkflow() {
		var id = user.id();
		if (!unlimited(id) && count("select count(*) from workflow where owner_id = ?", id) >= workflows) {
			throw new LimitReached("you can have at most " + workflows + " workflows");
		}
	}

	/** @throws LimitReached if this account may not start another run */
	public void requireRoomForRun(long userId) {
		var account = account(userId).orElse(null);
		if (account == null || account.owner()) {
			return;
		}
		if (account.suspended()) {
			throw new LimitReached("this account is suspended");
		}
		if (count("select count(*) from webhook_event where owner_id = ? and received_at > now() - interval '1 day'",
				userId) >= eventsPerDay) {
			throw new LimitReached("you can start at most " + eventsPerDay + " runs a day");
		}
		if (count("select coalesce(sum(octet_length(body)), 0) from webhook_event where owner_id = ?", userId)
				+ count("select coalesce(sum(octet_length(body)), 0) from wait_event where owner_id = ?", userId)
				+ count("""
						select coalesce(sum(octet_length(step.output::text)), 0) from run_step step
						join run on run.id = step.run_id
						join webhook_event event on event.id = run.event_id
						where event.owner_id = ?""", userId) >= storageBytes) {
			throw new LimitReached("your run history is full; it empties as old runs are deleted");
		}
	}

	/** The server's mail account writes to another user only at their own address, which they have proved. */
	public void requireMayEmail(List<String> recipients) {
		var id = user.id();
		var account = account(id).orElseThrow();
		if (account.owner()) {
			return;
		}
		if (recipients.size() != 1 || !recipients.getFirst().equalsIgnoreCase(account.login())) {
			throw new LimitReached("email can only be sent to your own address, " + account.login());
		}
		jdbc.sql("delete from sent_email where sent_at < now() - interval '1 day'").update();
		if (count("select count(*) from sent_email where owner_id = ?", id) >= emailsPerDay) {
			throw new LimitReached("you can send at most " + emailsPerDay + " emails a day");
		}
	}

	public void emailSent() {
		jdbc.sql("insert into sent_email (owner_id) values (?)").param(user.id()).update();
	}

	private long count(String sql, long userId) {
		return jdbc.sql(sql).param(userId).query(Long.class).single();
	}

	private Optional<Account> account(long userId) {
		return jdbc.sql("select login, owner, suspended from app_user where id = ?")
				.param(userId)
				.query((row, n) -> new Account(row.getString(1), row.getBoolean(2), row.getBoolean(3)))
				.optional();
	}
}
