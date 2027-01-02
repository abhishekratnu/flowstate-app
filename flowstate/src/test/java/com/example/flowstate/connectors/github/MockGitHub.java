package com.example.flowstate.connectors.github;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** GitHub's sign-in, and the three questions asked about who signed in. */
class MockGitHub {

	static final String TOKEN = "ghu_test-only-token";

	/** Who signs in next. */
	volatile long userId = 100;
	volatile String login = "ann";
	/** As {@code /user/installations} lists them, in JSON. */
	final List<String> installations = new ArrayList<>();
	/** Organisation name to the signed-in user's role in it. */
	final Map<String, String> roles = new HashMap<>();
	final List<Map<String, String>> exchanges = new ArrayList<>();
	private final Map<String, String> challenges = new LinkedHashMap<>();
	private final HttpServer server;

	MockGitHub() {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		server.createContext("/login/oauth/access_token", this::token);
		server.createContext("/user", this::user);
		server.start();
	}

	String base() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	void reset() {
		userId = 100;
		login = "ann";
		installations.clear();
		roles.clear();
		exchanges.clear();
		challenges.clear();
	}

	void install(long id, long account, String name, String type) {
		installations.add("""
				{"id":%d,"account":{"id":%d,"login":"%s","type":"%s"},"suspended_at":null}"""
				.formatted(id, account, name, type));
	}

	/** The user presses Authorize. Returns the query the browser comes back with. */
	Map<String, String> allow(String authorizeUrl) {
		var asked = query(URI.create(authorizeUrl).getRawQuery());
		var code = "code-" + challenges.size();
		challenges.put(code, asked.get("code_challenge"));
		return Map.of("code", code, "state", asked.get("state"));
	}

	private void token(HttpExchange exchange) throws IOException {
		var form = query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		exchanges.add(form);
		var challenge = challenges.remove(form.get("code"));
		var right = challenge != null && challenge.equals(hash(form.get("code_verifier")));
		answer(exchange, 200, right ? "{\"access_token\":\"" + TOKEN + "\",\"token_type\":\"bearer\"}"
				: "{\"error\":\"bad_verification_code\"}");
	}

	private void user(HttpExchange exchange) throws IOException {
		if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
			answer(exchange, 401, "{}");
			return;
		}
		var path = exchange.getRequestURI().getPath();
		if (path.equals("/user")) {
			answer(exchange, 200, "{\"id\":%d,\"login\":\"%s\"}".formatted(userId, login));
		}
		else if (path.equals("/user/installations")) {
			answer(exchange, 200, "{\"total_count\":%d,\"installations\":[%s]}".formatted(installations.size(),
					String.join(",", installations)));
		}
		else if (path.startsWith("/user/memberships/orgs/")) {
			var role = roles.get(path.substring(path.lastIndexOf('/') + 1));
			answer(exchange, role == null ? 404 : 200, "{\"state\":\"active\",\"role\":\"" + role + "\"}");
		}
		else {
			answer(exchange, 404, "{}");
		}
	}

	private static void answer(HttpExchange exchange, int status, String body) throws IOException {
		var bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
		exchange.sendResponseHeaders(status, bytes.length);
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
