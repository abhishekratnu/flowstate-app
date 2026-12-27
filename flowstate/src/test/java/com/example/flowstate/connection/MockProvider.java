package com.example.flowstate.connection;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Another company's login page, token address and API, as strict about the protocol as a real one. */
public class MockProvider {

	public static final String CLIENT_ID = "mock-client";
	public static final String CLIENT_SECRET = "mock-client-secret";

	private record Grant(String redirectUri, String challenge) {
	}

	/** How long new access tokens last, or null to leave that out. */
	public volatile Integer expiresIn = 3600;
	public volatile boolean givesRefreshTokens = true;
	/** What the token address answers instead of tokens, or null. */
	public volatile String refuseWith;
	/** How long a refresh, or a call to /slow, takes, so that something else can happen meanwhile. */
	public volatile long slowness;

	public final AtomicInteger refreshes = new AtomicInteger();
	/** The Authorization header of each call to the API. */
	public final List<String> calls = new CopyOnWriteArrayList<>();
	public final Set<String> accessTokens = ConcurrentHashMap.newKeySet();
	private final Set<String> refreshTokens = ConcurrentHashMap.newKeySet();
	private final Map<String, Grant> codes = new ConcurrentHashMap<>();
	private final HttpServer server;

	public MockProvider(int port) {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		server.setExecutor(Executors.newCachedThreadPool(task -> {
			var thread = new Thread(task);
			thread.setDaemon(true);
			return thread;
		}));
		server.createContext("/authorize", this::authorize);
		server.createContext("/token", this::token);
		server.createContext("/api", this::api);
		server.createContext("/slow", exchange -> {
			pause();
			answer(exchange, 200, "application/json", "{}");
		});
		server.start();
	}

	public String base() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	public void reset() {
		expiresIn = 3600;
		givesRefreshTokens = true;
		refuseWith = null;
		slowness = 0;
		refreshes.set(0);
		calls.clear();
		accessTokens.clear();
		refreshTokens.clear();
		codes.clear();
	}

	/** The owner presses Allow. Returns the address the browser is then sent to. */
	public String allow(String authorizeUrl) {
		var asked = query(URI.create(authorizeUrl).getRawQuery());
		require("code".equals(asked.get("response_type")), "response_type");
		require(CLIENT_ID.equals(asked.get("client_id")), "client_id");
		require("S256".equals(asked.get("code_challenge_method")), "code_challenge_method");
		require(asked.get("code_challenge") != null && asked.get("state") != null, "code_challenge and state");
		var code = "code-" + UUID.randomUUID();
		codes.put(code, new Grant(asked.get("redirect_uri"), asked.get("code_challenge")));
		return asked.get("redirect_uri") + "?code=" + code + "&state=" + encode(asked.get("state"));
	}

	/** The owner presses Deny. */
	public String deny(String authorizeUrl) {
		var asked = query(URI.create(authorizeUrl).getRawQuery());
		return asked.get("redirect_uri") + "?error=access_denied&state=" + encode(asked.get("state"));
	}

	private void authorize(HttpExchange exchange) throws IOException {
		var url = exchange.getRequestURI().toString();
		answer(exchange, 200, "text/html", """
				<h1>Mock provider</h1><p>Let Flowstate use your mock account?</p>
				<p><a href="%s">Allow</a> <a href="%s">Deny</a></p>"""
				.formatted(allow(url).replace("&", "&amp;"), deny(url).replace("&", "&amp;")));
	}

	private void token(HttpExchange exchange) throws IOException {
		var form = query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		var basic = "Basic " + Base64.getEncoder()
				.encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
		if (!basic.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
			answer(exchange, 401, "application/json", "{\"error\":\"invalid_client\"}");
			return;
		}
		var refused = refuseWith;
		if ("refresh_token".equals(form.get("grant_type"))) {
			refreshes.incrementAndGet();
			pause();
			// a refresh token works once
			if (refused == null && !refreshTokens.remove(String.valueOf(form.get("refresh_token")))) {
				refused = "invalid_grant";
			}
		}
		else {
			var grant = codes.remove(String.valueOf(form.get("code")));
			if (refused == null && (grant == null || !grant.redirectUri().equals(form.get("redirect_uri"))
					|| !grant.challenge().equals(challenge(form.get("code_verifier"))))) {
				refused = "invalid_grant";
			}
		}
		if (refused != null) {
			answer(exchange, refused.equals("down") ? 503 : 400, "application/json",
					"{\"error\":\"" + refused + "\",\"error_description\":\"no\"}");
			return;
		}
		var access = "access-" + UUID.randomUUID();
		accessTokens.add(access);
		var json = new StringBuilder("{\"access_token\":\"" + access + "\",\"token_type\":\"Bearer\"");
		if (expiresIn != null) {
			json.append(",\"expires_in\":").append(expiresIn);
		}
		if (givesRefreshTokens) {
			var refresh = "refresh-" + UUID.randomUUID();
			refreshTokens.add(refresh);
			json.append(",\"refresh_token\":\"").append(refresh).append('"');
		}
		answer(exchange, 200, "application/json", json.append('}').toString());
	}

	/** Repeats the credentials it was sent, as a careless API might. */
	private void api(HttpExchange exchange) throws IOException {
		var sent = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
		calls.add(sent);
		var known = sent.startsWith("Bearer ") && accessTokens.contains(sent.substring(7));
		answer(exchange, known ? 200 : 401, "application/json",
				"{\"user\":\"Ada\",\"sent\":\"" + sent + "\"}");
	}

	private void pause() {
		try {
			Thread.sleep(slowness);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static void answer(HttpExchange exchange, int status, String type, String body) throws IOException {
		var bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", type);
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static String challenge(String verifier) {
		try {
			var digest = MessageDigest.getInstance("SHA-256")
					.digest(String.valueOf(verifier).getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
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

	private static String encode(String text) {
		return URLEncoder.encode(text, StandardCharsets.UTF_8);
	}

	private static void require(boolean condition, String what) {
		if (!condition) {
			throw new IllegalArgumentException("the provider was not sent a proper " + what);
		}
	}
}
