package com.example.flowstate.engine.steps;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * For requests that must not reach a private address. The name is resolved here, and the connection is made to
 * the addresses that passed, so an address cannot change between the check and the connection.
 */
final class GuardedClient {

	/** Refused before anything was sent. */
	static final class Refused extends UnknownHostException {
		Refused(String host) {
			super(host + " is not a public address, so it cannot be called");
		}
	}

	/** Resolves a name, and refuses it if any of its addresses is not allowed. */
	private static DnsResolver only(Predicate<InetAddress> allowed) {
		return new DnsResolver() {
			@Override
			public InetAddress[] resolve(String host) throws UnknownHostException {
				var found = InetAddress.getAllByName(host);
				for (var address : found) {
					if (!allowed.test(address)) {
						throw new Refused(host);
					}
				}
				return found;
			}

			@Override
			public String resolveCanonicalHostname(String host) {
				return host;
			}
		};
	}

	private final CloseableHttpClient client;
	private final Duration timeout;
	private final int maxResponseBytes;

	GuardedClient(Duration timeout, int maxResponseBytes) {
		this(timeout, maxResponseBytes, Addresses::isPublic);
	}

	/** For tests, which have only local servers to call. */
	GuardedClient(Duration timeout, int maxResponseBytes, Predicate<InetAddress> allowed) {
		this.timeout = timeout;
		this.maxResponseBytes = maxResponseBytes;
		var connections = PoolingHttpClientConnectionManagerBuilder.create()
				.setDnsResolver(only(allowed))
				.setDefaultConnectionConfig(ConnectionConfig.custom()
						.setConnectTimeout(Timeout.ofSeconds(10))
						.setSocketTimeout(Timeout.ofMilliseconds(timeout.toMillis()))
						.build())
				.build();
		client = HttpClients.custom()
				.setConnectionManager(connections)
				// every request connects, and so is checked
				.setConnectionReuseStrategy((request, response, context) -> false)
				.disableRedirectHandling()
				.disableAutomaticRetries()
				.disableCookieManagement()
				.disableAuthCaching()
				.disableContentCompression()
				.build();
	}

	HttpStep.Answer send(java.net.http.HttpRequest written, byte[] body) throws IOException {
		var request = new HttpUriRequestBase(written.method(), written.uri());
		written.headers().map().forEach((name, values) -> values.forEach(value -> request.addHeader(name, value)));
		if (body != null) {
			request.setEntity(new ByteArrayEntity(body, null));
		}
		// the socket timeout is for each read; this one is for the whole exchange
		var deadline = CompletableFuture.delayedExecutor(timeout.toMillis(), TimeUnit.MILLISECONDS);
		var timer = CompletableFuture.runAsync(request::cancel, deadline);
		try {
			return client.execute(request, response -> {
				var entity = response.getEntity();
				var bytes = new byte[0];
				if (entity != null) {
					bytes = entity.getContent().readNBytes(maxResponseBytes + 1);
					if (bytes.length > maxResponseBytes) {
						// closing it without reading the rest
						request.cancel();
						throw new IOException("the answer is larger than " + maxResponseBytes + " bytes");
					}
				}
				Map<String, List<String>> headers = new java.util.HashMap<>();
				for (var header : response.getHeaders()) {
					headers.computeIfAbsent(header.getName(), name -> new ArrayList<>()).add(header.getValue());
				}
				return new HttpStep.Answer(response.getCode(), bytes,
						HttpHeaders.of(headers, (name, value) -> true).firstValue("Content-Type").orElse(""));
			});
		}
		finally {
			timer.cancel(false);
		}
	}
}
