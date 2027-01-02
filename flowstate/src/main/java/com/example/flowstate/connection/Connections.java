package com.example.flowstate.connection;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import com.example.flowstate.installation.InstallationStore;
import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Auth;
import com.example.flowstate.connector.Connector;

import tools.jackson.databind.json.JsonMapper;

/** The owner's accounts at other apps: connecting them, and letting steps use them. */
@Service
public class Connections implements Accounts {

	/**
	 * What the owner may see of a connection.
	 *
	 * @param header null for OAuth2, where it is always the same
	 */
	public record View(long id, String app, String name, String status, List<String> hosts, String header,
			Instant createdAt) {
	}

	/** @param missing the environment variables that still have to be set before it can be connected */
	public record App(String id, String label, String kind, List<String> hosts, List<String> missing) {
	}

	/** Why a connection was not made. */
	public static class NotConnected extends Exception {
		NotConnected(String reason) {
			super(reason);
		}
	}

	/** What is encrypted. An API key has only the first. */
	private record Credentials(String accessToken, String refreshToken) {
	}

	private final InstallationStore installations;
	private static final Logger LOG = LoggerFactory.getLogger(Connections.class);

	private static final Pattern NAME = Pattern.compile("[^\\p{Cntrl}{}]{1,64}");
	private static final Pattern KEY = Pattern.compile("[!-~]([ -~]{0,8190}[!-~])?");
	private static final Pattern PREFIX = Pattern.compile("[ -~]{0,64}");
	private static final int MAX_HOSTS = 20;
	/** How long the owner has to sign in at the other app. */
	private static final Duration PENDING_FOR = Duration.ofMinutes(10);
	/** A token this close to its end may be over when it arrives. */
	private static final Duration MARGIN = Duration.ofMinutes(1);
	private static final String PENDING = "oauth state";

	private final ConnectionStore store;
	private final Vault vault;
	private final OAuthClient oauth;
	private final Map<String, Connector> connectors;
	private final Environment environment;
	private final TransactionTemplate transaction;
	private final ApplicationEventPublisher events;
	private final JsonMapper json;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	Connections(ConnectionStore store, Vault vault, OAuthClient oauth, List<Connector> connectors,
			Environment environment, TransactionTemplate transaction, ApplicationEventPublisher events,
			JsonMapper json, Clock clock, InstallationStore installations) {
		this.installations = installations;
		this.store = store;
		this.vault = vault;
		this.oauth = oauth;
		this.connectors = connectors.stream().collect(Collectors.toMap(Connector::id, Function.identity()));
		this.environment = environment;
		this.transaction = transaction;
		this.events = events;
		this.json = json;
		this.clock = clock;
	}

	/** Whether there is a key to encrypt with. */
	public boolean isReady() {
		return vault.isReady();
	}

	public List<App> apps() {
		return connectors.values().stream()
				.filter(connector -> connector.auth().isPresent())
				.map(connector -> {
					var auth = connector.auth().get();
					var needed = new ArrayList<String>();
					if (auth instanceof Auth.OAuth2 oauth2) {
						needed.add(variable(connector.id(), "CLIENT_ID"));
						if (oauth2.needsSecret()) {
							needed.add(variable(connector.id(), "CLIENT_SECRET"));
						}
					}
					return new App(connector.id(), connector.label(), auth instanceof Auth.OAuth2 ? "oauth2" : "api_key",
							auth.hosts(),
							needed.stream().filter(name -> !StringUtils.hasText(environment.getProperty(name))).toList());
				})
				.sorted((a, b) -> a.label().compareToIgnoreCase(b.label()))
				.toList();
	}

	public List<View> all() {
		return store.all().stream().map(this::view).toList();
	}

	public Optional<View> find(long id) {
		return store.find(id).map(this::view);
	}

	private View view(ConnectionStore.Row row) {
		// the app may have been taken out since
		var hosts = row.hosts() != null || connectors.containsKey(row.app()) ? hosts(row) : List.<String>of();
		return new View(row.id(), row.app(), row.name(), row.status(), hosts, row.header(), row.createdAt());
	}

	// API keys

	/** @param hosts like the header and prefix, only for an app that leaves them to the owner */
	@Transactional
	public View addKey(String app, String name, String key, List<String> hosts, String header, String prefix) {
		vault.requireReady();
		if (!(auth(app) instanceof Auth.ApiKey auth)) {
			throw new IllegalArgumentException(app + " is not connected with a key");
		}
		requireFreeName(name);
		String origins = null;
		if (auth.hosts().isEmpty()) {
			if (hosts == null || hosts.isEmpty() || hosts.size() > MAX_HOSTS) {
				throw new IllegalArgumentException("say which hosts the key may be sent to, at most " + MAX_HOSTS);
			}
			origins = hosts.stream().map(Origins::parse).distinct().collect(Collectors.joining(" "));
			header = StringUtils.hasText(header) ? header.strip() : auth.header();
			prefix = prefix == null ? auth.prefix() : prefix;
		}
		else {
			header = auth.header();
			prefix = auth.prefix();
		}
		requireSendable(header, prefix, key);
		var id = store.nextId();
		insert(new ConnectionStore.Row(id, app, name.strip(), null, lock(id, new Credentials(key.strip(), null)), null,
				origins, header, prefix, null));
		return find(id).orElseThrow();
	}

	/** @return empty if there is no such connection */
	@Transactional
	public Optional<View> replaceKey(long id, String key) {
		var row = store.find(id).orElse(null);
		if (row == null) {
			return Optional.empty();
		}
		if (!(auth(row.app()) instanceof Auth.ApiKey)) {
			throw new IllegalArgumentException(row.name() + " is not connected with a key");
		}
		requireSendable(row.header(), row.prefix(), key);
		store.replaceCredentials(id, lock(id, new Credentials(key.strip(), null)), null);
		events.publishEvent(new ConnectionReady(row.name()));
		return find(id);
	}

	/** The messages leave the key out. */
	private static void requireSendable(String header, String prefix, String key) {
		if (key == null || !KEY.matcher(key.strip()).matches()) {
			throw new IllegalArgumentException("the key is empty or holds characters that cannot be sent");
		}
		if (!PREFIX.matcher(prefix).matches()) {
			throw new IllegalArgumentException("the text before the key is too long or cannot be sent");
		}
		try {
			HttpRequest.newBuilder(URI.create("https://unused.invalid")).header(header, "x");
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("this header cannot be set: " + header);
		}
	}

	// OAuth2

	/** @return where to send the owner's browser */
	public String start(String app, String name, String redirectUri) {
		vault.requireReady();
		var client = client(app);
		requireFreeName(name);
		return start(client, name.strip(), null, redirectUri);
	}

	/** The same for a connection that exists, whose tokens are then replaced. */
	public Optional<String> restart(long id, Function<String, String> redirectUri) {
		vault.requireReady();
		return store.find(id).map(row -> start(client(row.app()), row.name(), id, redirectUri.apply(row.app())));
	}

	private String start(OAuthClient.Client client, String name, Long id, String redirectUri) {
		var bytes = new byte[32];
		random.nextBytes(bytes);
		var state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		var start = oauth.start(client, state, redirectUri);
		store.savePending(hash(state), new ConnectionStore.Pending(client.app(), name, id,
				vault.lock(start.verifier(), PENDING), redirectUri), clock.instant().plus(PENDING_FOR));
		return start.url();
	}

	/**
	 * The browser is back.
	 *
	 * @return false if the app also sends events, and this account may not have them
	 * @throws NotConnected with "expired", "denied", "refused" or "name"
	 */
	public boolean finish(String app, String state, String code, String error) throws NotConnected {
		var pending = state == null ? null : store.takePending(hash(state)).orElse(null);
		// an app must not be able to finish what was begun with another
		if (pending == null || !pending.app().equals(app)) {
			throw new NotConnected("expired");
		}
		if (code == null || error != null) {
			throw new NotConnected("access_denied".equals(error) ? "denied" : "refused");
		}
		OAuthClient.Tokens tokens;
		try {
			tokens = oauth.exchange(client(app), code, vault.open(pending.verifier(), PENDING), pending.redirectUri());
		}
		catch (OAuthClient.Refused e) {
			LOG.warn("{} gave no token for a new connection: {}", app, e.getMessage());
			throw new NotConnected("refused");
		}
		boolean saved;
		try {
			saved = Boolean.TRUE.equals(transaction.execute(status -> save(pending, tokens)));
		}
		catch (NameTaken e) {
			throw new NotConnected("name");
		}
		if (!saved) {
			throw new NotConnected("expired");
		}
		return installed(app, tokens);
	}

	/** For an app that connecting also installs: remembers where, so that its events find their way. */
	private boolean installed(String app, OAuthClient.Tokens tokens) {
		var events = connectors.get(app).appEvents().filter(AppEvents::installedByConnecting).orElse(null);
		if (events == null) {
			return true;
		}
		try {
			var found = events.installedWith(tokens.access(), tokens.answer());
			found.ifPresent(installation -> installations.save(app, installation.id(), installation.account()));
			return found.isPresent();
		}
		catch (IOException e) {
			LOG.warn("{} did not say who connected: {}", app, e.getMessage());
			return false;
		}
	}

	private boolean save(ConnectionStore.Pending pending, OAuthClient.Tokens tokens) {
		var credentials = new Credentials(tokens.access(), tokens.refresh());
		if (pending.connectionId() == null) {
			var id = store.nextId();
			insert(new ConnectionStore.Row(id, pending.app(), pending.name(), null, lock(id, credentials),
					tokens.expiresAt(), null, null, null, null));
			return true;
		}
		var id = pending.connectionId();
		// false if it was deleted in the meantime
		if (!store.replaceCredentials(id, lock(id, credentials), tokens.expiresAt())) {
			return false;
		}
		events.publishEvent(new ConnectionReady(pending.name()));
		return true;
	}

	/** @return false if there is no such connection */
	@Transactional
	public boolean delete(long id) {
		var row = store.find(id);
		if (row.isEmpty() || !store.delete(id)) {
			return false;
		}
		events.publishEvent(new ConnectionReady(row.get().name()));
		return true;
	}

	// what steps use

	@Override
	public Permit permit(String name) {
		var row = existing(store.find(name), name);
		return new Permit(headerOf(row), hosts(row));
	}

	@Override
	public Access access(String name) throws IOException, ReconnectNeeded {
		var row = existing(store.find(name), name);
		if (row.isBroken()) {
			throw new ReconnectNeeded(name);
		}
		return hasRunOut(row) ? renew(name, this::hasRunOut) : access(row, open(row));
	}

	@Override
	public Optional<Access> renewed(String name, Access refused) throws IOException, ReconnectNeeded {
		if (open(existing(store.find(name), name)).refreshToken() == null) {
			return Optional.empty();
		}
		return Optional.of(renew(name, row -> open(row).accessToken().equals(refused.secret())));
	}

	@Override
	public void lost(String name, Access refused) throws ReconnectNeeded {
		var broken = transaction.execute(status -> {
			var row = existing(store.lock(name), name);
			// reconnected in the meantime: the new one has not been tried
			if (!row.isBroken() && !open(row).accessToken().equals(refused.secret())) {
				return false;
			}
			if (!row.isBroken()) {
				broken(row, "the app no longer accepts it");
			}
			return true;
		});
		if (broken) {
			throw new ReconnectNeeded(name);
		}
	}

	private boolean hasRunOut(ConnectionStore.Row row) {
		return row.expiresAt() != null && clock.instant().plus(MARGIN).isAfter(row.expiresAt());
	}

	private record Renewal(Access access, boolean broken, String error) {
	}

	/**
	 * One at a time for each connection: apps often accept a refresh token only once.
	 *
	 * @param stale asked again once it is our turn, as someone else may just have done it
	 */
	private Access renew(String name, Predicate<ConnectionStore.Row> stale) throws IOException, ReconnectNeeded {
		var renewal = transaction.execute(status -> {
			var row = existing(store.lock(name), name);
			if (row.isBroken()) {
				return new Renewal(null, true, null);
			}
			var credentials = open(row);
			if (!stale.test(row)) {
				return new Renewal(access(row, credentials), false, null);
			}
			if (credentials.refreshToken() == null) {
				return broken(row, "its token has ended and cannot be renewed");
			}
			try {
				var tokens = oauth.refresh(client(row.app()),
						new OAuthClient.Tokens(credentials.accessToken(), credentials.refreshToken(), null));
				var fresh = new Credentials(tokens.access(), tokens.refresh());
				store.replaceCredentials(row.id(), lock(row.id(), fresh), tokens.expiresAt());
				return new Renewal(access(row, fresh), false, null);
			}
			catch (OAuthClient.Refused e) {
				return e.isFinal() ? broken(row, "access was withdrawn") : new Renewal(null, false, e.getMessage());
			}
		});
		if (renewal.broken()) {
			throw new ReconnectNeeded(name);
		}
		if (renewal.error() != null) {
			throw new IOException("the access of connection " + name + " could not be renewed: " + renewal.error());
		}
		return renewal.access();
	}

	private Renewal broken(ConnectionStore.Row row, String why) {
		LOG.warn("connection '{}' needs reconnecting: {}", row.name(), why);
		store.markBroken(row.id());
		return new Renewal(null, true, null);
	}

	private Access access(ConnectionStore.Row row, Credentials credentials) {
		var prefix = row.prefix() == null ? "Bearer " : row.prefix();
		return new Access(headerOf(row), prefix + credentials.accessToken(), credentials.accessToken());
	}

	private static String headerOf(ConnectionStore.Row row) {
		return row.header() == null ? "Authorization" : row.header();
	}

	private List<String> hosts(ConnectionStore.Row row) {
		return row.hosts() != null ? Arrays.asList(row.hosts().split(" "))
				: auth(row.app()).hosts().stream().map(Origins::parse).toList();
	}

	private static ConnectionStore.Row existing(Optional<ConnectionStore.Row> row, String name) {
		return row.orElseThrow(() -> new IllegalArgumentException("no connection called " + name));
	}

	// shared

	private Auth auth(String app) {
		return Optional.ofNullable(app).map(connectors::get).flatMap(Connector::auth)
				.orElseThrow(() -> new IllegalArgumentException("there is no app " + app + " to connect"));
	}

	private OAuthClient.Client client(String app) {
		if (!(auth(app) instanceof Auth.OAuth2 auth)) {
			throw new IllegalArgumentException(app + " is not connected by signing in");
		}
		return new OAuthClient.Client(app, required(variable(app, "CLIENT_ID")),
				auth.needsSecret() ? required(variable(app, "CLIENT_SECRET")) : "", auth);
	}

	private static String variable(String app, String what) {
		return "FLOWSTATE_OAUTH_" + app.toUpperCase(Locale.ROOT).replace('-', '_') + "_" + what;
	}

	private String required(String variable) {
		var value = environment.getProperty(variable);
		if (!StringUtils.hasText(value)) {
			throw new IllegalArgumentException("environment variable " + variable + " is not set");
		}
		return value;
	}

	private void requireFreeName(String name) {
		if (name == null || name.isBlank() || !NAME.matcher(name.strip()).matches()) {
			throw new IllegalArgumentException("give the connection a name of at most 64 characters, without { or }");
		}
		if (store.find(name.strip()).isPresent()) {
			throw new NameTaken(name.strip());
		}
	}

	private void insert(ConnectionStore.Row row) {
		try {
			store.insert(row);
		}
		catch (DuplicateKeyException e) {
			throw new NameTaken(row.name());
		}
	}

	static class NameTaken extends IllegalArgumentException {
		NameTaken(String name) {
			super("another connection is already called " + name);
		}
	}

	private byte[] lock(long id, Credentials credentials) {
		return vault.lock(json.writeValueAsString(credentials), "connection " + id);
	}

	private Credentials open(ConnectionStore.Row row) {
		return json.readValue(vault.open(row.credentials(), "connection " + row.id()), Credentials.class);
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
