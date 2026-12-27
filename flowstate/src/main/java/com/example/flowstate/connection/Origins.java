package com.example.flowstate.connection;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Scheme, host and port, written one way so that they can be compared. */
public final class Origins {

	private static final Set<String> THIS_MACHINE = Set.of("localhost", "127.0.0.1", "[::1]");

	private Origins() {
	}

	/**
	 * A host as someone types it. Credentials only travel encrypted, except within this machine.
	 *
	 * @throws IllegalArgumentException if it is anything more or less than a host
	 */
	static String parse(String typed) {
		var text = typed == null ? "" : typed.strip();
		URI uri;
		try {
			uri = URI.create(text.contains("://") ? text : "https://" + text);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("not a host: " + text);
		}
		var bare = uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
				&& uri.getRawFragment() == null && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"));
		if (!bare) {
			throw new IllegalArgumentException("not a host, such as api.example.com: " + text);
		}
		var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
		var isLocal = THIS_MACHINE.contains(uri.getHost().toLowerCase(Locale.ROOT));
		if (!scheme.equals("https") && !(scheme.equals("http") && isLocal)) {
			throw new IllegalArgumentException("credentials are only sent over https: " + text);
		}
		return of(uri);
	}

	public static String of(URI uri) {
		var scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
		var usual = scheme.equals("https") ? 443 : 80;
		var port = uri.getPort() == -1 || uri.getPort() == usual ? "" : ":" + uri.getPort();
		return scheme + "://" + String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT) + port;
	}
}
