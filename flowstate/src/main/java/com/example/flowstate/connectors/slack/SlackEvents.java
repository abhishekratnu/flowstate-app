package com.example.flowstate.connectors.slack;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.connector.WebhookVerifier;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The events of every workspace the one Slack app is in. Connecting Slack is what installs it, so the
 * workspace is whatever Slack says when it hands out the token.
 */
class SlackEvents implements AppEvents {

	private static final String CLIENT_ID = "FLOWSTATE_OAUTH_SLACK_CLIENT_ID";
	private static final String SIGNING_SECRET = "SLACK_WEBHOOK_SECRET";
	private static final Pattern ID = Pattern.compile("[A-Z0-9]{1,32}");
	private static final List<EventType> EVENTS = List.of(new EventType("app_mention", "Mentions of the bot"),
			new EventType("message", "Messages in public channels the bot is in"),
			new EventType("reaction_added", "Reactions added"));

	private final WebhookVerifier verifier;
	private final JsonMapper json;
	private final Environment environment;
	private final String base;
	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(Duration.ofSeconds(10))
			.build();

	SlackEvents(WebhookVerifier verifier, JsonMapper json, Environment environment, String base) {
		this.verifier = verifier;
		this.json = json;
		this.environment = environment;
		this.base = base;
	}

	@Override
	public List<EventType> events() {
		return EVENTS;
	}

	@Override
	public List<String> missing() {
		return Stream.of(CLIENT_ID, SIGNING_SECRET)
				.filter(name -> !StringUtils.hasText(environment.getProperty(name)))
				.toList();
	}

	@Override
	public boolean installedByConnecting() {
		return true;
	}

	/**
	 * Only for an admin of the workspace: the events show what the bot sees, which takes in channels an
	 * ordinary member may not be in.
	 */
	@Override
	@SuppressWarnings("unchecked")
	public Optional<Installation> installedWith(String accessToken, Map<String, Object> answer) throws IOException {
		if (!(answer.get("team") instanceof Map<?, ?> team && answer.get("authed_user") instanceof Map<?, ?> who)) {
			return Optional.empty();
		}
		var id = String.valueOf(team.get("id"));
		var user = String.valueOf(who.get("id"));
		if (!ID.matcher(id).matches() || !ID.matcher(user).matches()) {
			return Optional.empty();
		}
		var request = HttpRequest.newBuilder(URI.create(base + "/api/users.info?user=" + user))
				.timeout(Duration.ofSeconds(10))
				.header("Authorization", "Bearer " + accessToken)
				.build();
		JsonNode found;
		try {
			found = json.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted");
		}
		catch (JacksonException e) {
			throw new IOException("Slack's answer could not be read");
		}
		var account = found.path("user");
		if (!found.path("ok").asBoolean(false)
				|| !(account.path("is_admin").asBoolean(false) || account.path("is_owner").asBoolean(false))) {
			return Optional.empty();
		}
		var name = team.get("name") instanceof String given && !given.isBlank() ? given : id;
		return Optional.of(new Installation(id, name.length() > 100 ? name.substring(0, 100) : name));
	}

	@Override
	public Optional<String> handshake(byte[] rawBody) {
		return verifier.handshake(rawBody);
	}

	@Override
	public Optional<Delivery> verify(UnaryOperator<String> header, byte[] rawBody) {
		var secret = environment.getProperty(SIGNING_SECRET);
		var eventId = secret == null ? null : verifier.verify("", header, rawBody, secret).orElse(null);
		if (eventId == null) {
			return Optional.empty();
		}
		JsonNode body;
		try {
			body = json.readTree(rawBody);
		}
		catch (JacksonException e) {
			return Optional.of(new Delivery(eventId, null, null, Change.NONE));
		}
		var team = body.path("team_id").asString("");
		if (!"event_callback".equals(body.path("type").asString("")) || !ID.matcher(team).matches()) {
			return Optional.of(new Delivery(eventId, null, null, Change.NONE));
		}
		var event = body.path("event");
		var change = "app_uninstalled".equals(event.path("type").asString("")) ? Change.REMOVED : Change.NONE;
		return Optional.of(new Delivery(eventId, team, kind(body, event), change));
	}

	/** Null for what starts nothing: above all what the bot did itself, or a workflow would answer itself. */
	private static String kind(JsonNode body, JsonNode event) {
		if (!event.path("bot_id").asString("").isEmpty()) {
			return null;
		}
		var user = event.path("user").asString("");
		for (var authorization : body.path("authorizations")) {
			if (!user.isEmpty() && user.equals(authorization.path("user_id").asString(""))
					&& !"app_mention".equals(event.path("type").asString(""))) {
				return null;
			}
		}
		return switch (event.path("type").asString("")) {
			case "app_mention" -> "app_mention";
			case "reaction_added" -> "reaction_added";
			case "message" -> {
				// edits, joins and the like have a subtype; private conversations are not for a whole workspace
				var subtype = event.path("subtype").asString("");
				var channel = event.path("channel_type").asString("channel");
				yield (subtype.isEmpty() || subtype.equals("file_share")) && channel.equals("channel") ? "message" : null;
			}
			default -> null;
		};
	}
}
