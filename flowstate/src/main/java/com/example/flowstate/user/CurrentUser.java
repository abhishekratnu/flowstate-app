package com.example.flowstate.user;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Whose data is being worked on: in a request, the account signed in; in a job, the account that owns what
 * the job is about. With neither there is no answer, so that nothing is read for nobody in particular.
 */
@Component
public class CurrentUser {

	/** Work done for an account outside any request. */
	public interface Work<T, E extends Exception> {
		T run() throws E;
	}

	private static final ThreadLocal<Long> ACTING = new ThreadLocal<>();

	private final JdbcClient jdbc;

	CurrentUser(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public long id() {
		return find().orElseThrow(() -> new IllegalStateException("no account to work for"));
	}

	/** Empty when nobody is signed in and no work is being done for anyone. */
	public Optional<Long> find() {
		var signedIn = SecurityContextHolder.getContext().getAuthentication();
		if (signedIn != null && signedIn.isAuthenticated() && !(signedIn instanceof AnonymousAuthenticationToken)) {
			return Optional.of(jdbc.sql("select id from app_user where login = ?").param(signedIn.getName())
					.query(Long.class).optional()
					.orElseThrow(() -> new IllegalStateException("the account signed in no longer exists")));
		}
		return Optional.ofNullable(ACTING.get());
	}

	public long ownerId() {
		return jdbc.sql("select id from app_user where owner").query(Long.class).single();
	}

	public <T, E extends Exception> T as(long userId, Work<T, E> work) throws E {
		var before = ACTING.get();
		ACTING.set(userId);
		try {
			return work.run();
		}
		finally {
			if (before == null) {
				ACTING.remove();
			}
			else {
				ACTING.set(before);
			}
		}
	}

	/** For tests, which work outside requests. */
	public void actAsOwner() {
		ACTING.set(ownerId());
	}

	public static void stopActing() {
		ACTING.remove();
	}
}
