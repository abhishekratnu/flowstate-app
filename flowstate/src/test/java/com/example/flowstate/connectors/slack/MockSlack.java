package com.example.flowstate.connectors.slack;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Slack's token address and the two API methods used, answering as Slack does: errors come as 200. */
class MockSlack {

	static final String TOKEN = "xoxb-test-only-token";

	record Call(String method, String authorization, String body) {
	}

	/** An error code to answer every API call with, or null. */
	volatile String refuseWith;
	final List<Call> calls = new CopyOnWriteArrayList<>();
	/** What the token address was sent. */
	final List<Map<String, String>> exchanges = new ArrayList<>();
	final List<String> exchangeAuthorizations = new ArrayList<>();
	private String challenge;
	/** The workspace whoever signs in next belongs to. */
	volatile String team;
	/** Whether they are an admin of it. */
	volatile boolean admin;
	private final HttpServer server;

	MockSlack() {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		server.createContext("/api/oauth.v2.access", this::token);
		server.createContext("/api/chat.postMessage", exchange -> api(exchange, "chat.postMessage",
				"{\"ok\":true,\"channel\":\"C123\",\"ts\":\"1700000000.000100\"}"));
		server.createContext("/api/reactions.add", exchange -> api(exchange, "reactions.add", "{\"ok\":true}"));
		// asked while connecting, so not counted among the calls that steps make
		server.createContext("/api/users.info", exchange -> answer(exchange,
				("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))
						? "{\"ok\":true,\"user\":{\"id\":\"U1\",\"is_admin\":" + admin + ",\"is_owner\":false}}"
						: "{\"ok\":false,\"error\":\"invalid_auth\"}"));
		server.start();
		reset();
	}

	String base() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	void reset() {
		refuseWith = null;
		calls.clear();
		exchanges.clear();
		exchangeAuthorizations.clear();
		challenge = null;
		team = "T1";
		admin = true;
	}

	/** The owner presses Allow. Returns the address the browser is then sent to. */
	String allow(String authorizeUrl) {
		var asked = query(URI.create(authorizeUrl).getRawQuery());
		challenge = asked.get("code_challenge");
		return asked.get("redirect_uri") + "?code=the-code&state=" + asked.get("state").replace("=", "%3D");
	}

	private void token(HttpExchange exchange) throws IOException {
		var form = query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		exchanges.add(form);
		exchangeAuthorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
		var right = "the-code".equals(form.get("code")) && challenge != null
				&& challenge.equals(hash(form.get("code_verifier")));
		answer(exchange, right ? """
				{"ok":true,"access_token":"%s","token_type":"bot","scope":"chat:write,reactions:write",
				"bot_user_id":"U0BOT","app_id":"A1","team":{"id":"%s","name":"Test %s"},"authed_user":{"id":"U1"}}"""
				.formatted(TOKEN, team, team)
				: "{\"ok\":false,\"error\":\"invalid_code\"}");
	}

	private void api(HttpExchange exchange, String method, String success) throws IOException {
		var authorization = exchange.getRequestHeaders().getFirst("Authorization");
		calls.add(new Call(method, authorization,
				new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
		var refused = refuseWith != null ? refuseWith
				: ("Bearer " + TOKEN).equals(authorization) ? null : "invalid_auth";
		answer(exchange, refused == null ? success : "{\"ok\":false,\"error\":\"" + refused + "\"}");
	}

	private static void answer(HttpExchange exchange, String body) throws IOException {
		var bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
		exchange.sendResponseHeaders(200, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static String hash(String verifier) {
		try {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
					.digest(String.valueOf(verifier).getBytes(StandardCharsets.US_ASCII)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Map<String, String> query(String text) {
		var values = new HashMap<String, String>();
		for (var pair : text.split("&")) {
			var parts = pair.split("=", 2);
			values.put(parts[0], parts.length == 1 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return values;
	}
}
