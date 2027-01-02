package com.example.flowstate.installation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Connector;

/** Connecting the signed-in user to the installations of an app that are theirs. */
@Service
public class Installations {

	/**
	 * @param missing the environment variables the server still needs
	 * @param connects whether connecting an account is what installs it
	 */
	public record App(String id, String label, List<String> missing, boolean connects,
			List<InstallationStore.Row> installations) {
	}

	private static final Logger LOG = LoggerFactory.getLogger(Installations.class);
	private static final Duration PENDING_FOR = Duration.ofMinutes(10);

	private final InstallationStore store;
	private final Map<String, Connector> connectors;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	Installations(InstallationStore store, List<Connector> connectors, TransactionTemplate transaction, Clock clock) {
		this.store = store;
		this.connectors = connectors.stream().filter(connector -> connector.appEvents().isPresent())
				.collect(Collectors.toMap(Connector::id, Function.identity()));
		this.transaction = transaction;
		this.clock = clock;
	}

	/** Whether signing in here is this class's to finish. */
	public boolean handles(String app) {
		return connectors.containsKey(app) && !events(app).installedByConnecting();
	}

	public List<App> apps() {
		var installed = store.all();
		return connectors.values().stream()
				.map(connector -> new App(connector.id(), connector.label(), events(connector.id()).missing(),
						events(connector.id()).installedByConnecting(),
						installed.stream().filter(row -> row.app().equals(connector.id())).toList()))
				.sorted((a, b) -> a.label().compareToIgnoreCase(b.label()))
				.toList();
	}

	/** @return where to send the browser */
	public String start(String app, String redirectUri) {
		return start(app, redirectUri, false);
	}

	private String start(String app, String redirectUri, boolean afterSetup) {
		var events = events(app);
		if (events.installedByConnecting()) {
			throw new IllegalArgumentException(app + " is connected like any account");
		}
		if (!events.missing().isEmpty()) {
			throw new IllegalArgumentException("set these on the server first: " + String.join(", ", events.missing()));
		}
		var bytes = new byte[32];
		random.nextBytes(bytes);
		var state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		store.saveState(hash(state), app, afterSetup, clock.instant().plus(PENDING_FOR));
		return events.signInUrl(state, redirectUri);
	}

	/**
	 * The browser is back, from signing in or from installing the app.
	 *
	 * @param installed whether the app sent it back after an installation
	 * @return where to send it next: a page of ours, or back to the app
	 */
	public String finish(String app, String state, String code, String error, boolean installed, String redirectUri) {
		var afterSetup = state == null ? null : store.takeState(hash(state), app).orElse(null);
		if (afterSetup == null) {
			// after installing, nothing here is to be believed: signing in says what is theirs
			if (installed && events(app).missing().isEmpty()) {
				return start(app, redirectUri, true);
			}
			return "/connections?failed=expired";
		}
		if (code == null || error != null) {
			return "/connections?failed=" + ("access_denied".equals(error) ? "denied" : "refused");
		}
		List<AppEvents.Installation> found;
		try {
			found = events(app).installations(code, state, redirectUri);
		}
		catch (AppEvents.Refused | IOException e) {
			LOG.warn("{} did not say which installations there are: {}", app, e.getMessage());
			return "/connections?failed=refused";
		}
		replace(app, found);
		if (!found.isEmpty()) {
			return "/connections?connected";
		}
		return afterSetup ? "/connections?failed=none" : events(app).installUrl();
	}

	/** What is no longer theirs is dropped. */
	private void replace(String app, List<AppEvents.Installation> found) {
		transaction.executeWithoutResult(status -> {
			var ids = found.stream().map(AppEvents.Installation::id).collect(Collectors.toSet());
			store.all().stream().filter(row -> row.app().equals(app) && !ids.contains(row.externalId()))
					.forEach(row -> store.delete(row.id()));
			found.forEach(installation -> store.save(app, installation.id(), installation.account()));
		});
	}

	/** @return false if the user has no such installation */
	public boolean disconnect(long id) {
		return store.delete(id);
	}

	private AppEvents events(String app) {
		var connector = connectors.get(app);
		if (connector == null) {
			throw new IllegalArgumentException("there is no app " + app + " to connect");
		}
		return connector.appEvents().orElseThrow();
	}

	private static byte[] hash(String state) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(state.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
