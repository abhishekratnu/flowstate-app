package com.example.flowstate.connectors.github;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.Hmac;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The GitHub App registered for this server. The token a user signs in with is used to learn which
 * installations are theirs, and then dropped.
 */
class GithubApp implements AppEvents {

	private static final String SLUG = "FLOWSTATE_GITHUB_APP_SLUG";
	private static final String CLIENT_ID = "FLOWSTATE_GITHUB_APP_CLIENT_ID";
	private static final String CLIENT_SECRET = "FLOWSTATE_GITHUB_APP_CLIENT_SECRET";
	private static final String SIGNING_SECRET = "FLOWSTATE_GITHUB_APP_SIGNING_SECRET";

	private static final Pattern KIND = Pattern.compile("[a-z0-9_]{1,64}");
	private static final Pattern LOGIN = Pattern.compile("[A-Za-z0-9-]{1,39}");
	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final int PAGE = 100;

	private static final List<EventType> EVENTS = Stream.of("issues:Issues", "issue_comment:Issue and PR comments",
			"pull_request:Pull requests", "pull_request_review:Pull request reviews",
			"pull_request_review_comment:Review comments", "push:Pushes", "create:Branch or tag created",
			"delete:Branch or tag deleted", "release:Releases", "commit_comment:Commit comments",
			"discussion:Discussions", "discussion_comment:Discussion comments", "fork:Forks", "star:Stars",
			"watch:Watchers", "label:Labels", "milestone:Milestones", "member:Collaborators",
			"repository:Repositories", "deployment:Deployments", "deployment_status:Deployment statuses",
			"workflow_run:Actions workflow runs", "workflow_job:Actions jobs", "check_run:Check runs",
			"check_suite:Check suites", "status:Commit statuses", "gollum:Wiki pages")
			.map(text -> text.split(":", 2))
			.map(parts -> new EventType(parts[0], parts[1]))
			.toList();

	private final Environment environment;
	private final JsonMapper json;
	private final String web;
	private final String api;
	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(TIMEOUT)
			.build();

	GithubApp(Environment environment, JsonMapper json, String web, String api) {
		this.environment = environment;
		this.json = json;
		this.web = web;
		this.api = api;
	}

	@Override
	public List<EventType> events() {
		return EVENTS;
	}

	@Override
	public List<String> missing() {
		return Stream.of(SLUG, CLIENT_ID, CLIENT_SECRET, SIGNING_SECRET)
				.filter(name -> !StringUtils.hasText(environment.getProperty(name)))
				.toList();
	}

	@Override
	public String signInUrl(String state, String redirectUri) {
		return web + "/login/oauth/authorize?" + form(Map.of("client_id", required(CLIENT_ID),
				"redirect_uri", redirectUri, "state", state, "code_challenge", sha256(verifier(state)),
				"code_challenge_method", "S256"));
	}

	@Override
	public String installUrl() {
		return web + "/apps/" + required(SLUG) + "/installations/new";
	}

	@Override
	public List<Installation> installations(String code, String state, String redirectUri)
			throws Refused, IOException {
		var token = token(code, state, redirectUri);
		var me = get(token, "/user").path("id").asLong();
		var mine = new ArrayList<Installation>();
		// a hundred installations is more than one person has; further pages are read all the same
		for (var page = 1; page <= 10; page++) {
			var found = get(token, "/user/installations?per_page=" + PAGE + "&page=" + page).path("installations");
			for (var installation : found) {
				var account = installation.path("account");
				var login = account.path("login").asString("");
				if (owns(token, me, account, login)) {
					mine.add(new Installation(installation.path("id").asString(), login));
				}
			}
			if (found.size() < PAGE) {
				break;
			}
		}
		return mine;
	}

	/**
	 * GitHub lists every installation the user can reach, which takes in organisations they only work in.
	 * Their events would show more than the user may see, so only an organisation's admin may connect it.
	 */
	private boolean owns(String token, long me, JsonNode account, String login) throws IOException, Refused {
		if (!"Organization".equals(account.path("type").asString(""))) {
			return account.path("id").asLong() == me;
		}
		if (!LOGIN.matcher(login).matches()) {
			return false;
		}
		var response = send(request(token, "/user/memberships/orgs/" + login));
		if (response.statusCode() != 200) {
			return false;
		}
		var membership = read(response.body());
		return "admin".equals(membership.path("role").asString(""))
				&& "active".equals(membership.path("state").asString(""));
	}

	@Override
	public Optional<Delivery> verify(UnaryOperator<String> header, byte[] rawBody) {
		var secret = environment.getProperty(SIGNING_SECRET);
		var signature = header.apply("X-Hub-Signature-256");
		if (!StringUtils.hasText(secret) || signature == null) {
			return Optional.empty();
		}
		var expected = "sha256=" + HexFormat.of().formatHex(Hmac.sha256(secret, rawBody));
		if (!Hmac.same(expected, signature)) {
			return Optional.empty();
		}
		var kind = header.apply("X-GitHub-Event");
		if (kind == null || !KIND.matcher(kind).matches() || kind.equals("ping")) {
			return Optional.of(new Delivery(expected, null, null, Change.NONE));
		}
		JsonNode body;
		try {
			body = read(new String(rawBody, StandardCharsets.UTF_8));
		}
		catch (Refused e) {
			return Optional.of(new Delivery(expected, null, null, Change.NONE));
		}
		var installation = body.path("installation").path("id").asString("");
		var change = !kind.equals("installation") ? Change.NONE : switch (body.path("action").asString("")) {
			case "deleted" -> Change.REMOVED;
			case "suspend" -> Change.SUSPENDED;
			case "unsuspend" -> Change.RESTORED;
			default -> Change.NONE;
		};
		// news about the installation itself is not one of the user's events
		var about = kind.equals("installation") || kind.equals("installation_repositories")
				|| kind.equals("github_app_authorization");
		return Optional.of(new Delivery(expected, installation.isEmpty() ? null : installation,
				about ? null : kind, change));
	}

	private String token(String code, String state, String redirectUri) throws Refused, IOException {
		var sent = form(Map.of("client_id", required(CLIENT_ID), "client_secret", required(CLIENT_SECRET), "code", code,
				"redirect_uri", redirectUri, "code_verifier", verifier(state)));
		var response = send(HttpRequest.newBuilder(URI.create(web + "/login/oauth/access_token"))
				.header("Accept", "application/json")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(sent)));
		var token = read(response.body()).path("access_token").asString("");
		if (response.statusCode() != 200 || token.isEmpty()) {
			// the body is not repeated: it is not ours to trust
			throw new Refused("GitHub gave no token");
		}
		return token;
	}

	private JsonNode get(String token, String path) throws IOException, Refused {
		var response = send(request(token, path));
		if (response.statusCode() != 200) {
			throw new Refused("GitHub answered " + response.statusCode() + " to " + path);
		}
		return read(response.body());
	}

	private HttpRequest.Builder request(String token, String path) {
		return HttpRequest.newBuilder(URI.create(api + path))
				.header("Accept", "application/vnd.github+json")
				.header("Authorization", "Bearer " + token);
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws IOException {
		try {
			return http.send(request.timeout(TIMEOUT).header("User-Agent", "Flowstate").build(),
					HttpResponse.BodyHandlers.ofString());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted");
		}
	}

	private JsonNode read(String body) throws Refused {
		try {
			return json.readTree(body);
		}
		catch (JacksonException e) {
			throw new Refused("GitHub's answer could not be read");
		}
	}

	/** The PKCE verifier, made from the single-use state so that it need not be kept. */
	private String verifier(String state) {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(Hmac.sha256(required(CLIENT_SECRET), ("pkce:" + state).getBytes(StandardCharsets.UTF_8)));
	}

	private static String sha256(String text) {
		try {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(
					MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String form(Map<String, String> values) {
		return new LinkedHashMap<>(values).entrySet().stream()
				.map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
				.collect(Collectors.joining("&"));
	}

	private String required(String variable) {
		var value = environment.getProperty(variable);
		if (!StringUtils.hasText(value)) {
			throw new IllegalArgumentException("environment variable " + variable + " is not set");
		}
		return value;
	}
}
