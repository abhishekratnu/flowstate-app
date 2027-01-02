package com.example.flowstate.engine.steps;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.Access;
import com.example.flowstate.connection.Accounts;
import com.example.flowstate.connection.Origins;
import com.example.flowstate.connection.ReconnectNeeded;
import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.StepInfo.Field;
import com.example.flowstate.engine.StepInfo.Kind;
import com.example.flowstate.engine.StepResult;
import com.example.flowstate.expression.Template;
import com.example.flowstate.limits.Limits;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls a web address. The scheme, host and port are written in the workflow, so event data cannot
 * choose where a request goes. Redirects are not followed, for the same reason.
 */
@Component
public class HttpStep implements Step {

	/** Everything up to the path must be literal. */
	private static final Pattern FIXED_START = Pattern.compile("https?://[^/?#{}@\\s\\\\]+(?=$|[/?#])");
	private static final Pattern DOT_SEGMENT = Pattern.compile("(^|/)\\.{1,2}(/|$)");
	private static final int ERROR_PREVIEW_CHARS = 200;

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(10))
			.build();
	private final JsonMapper json;
	private final Duration timeout;
	private final int maxResponseBytes;
	private final Accounts accounts;

	private final GuardedClient guarded;
	private final BooleanSupplier mayReachPrivate;

	@Autowired
	HttpStep(JsonMapper json, @Value("${flowstate.http.timeout}") Duration timeout,
			@Value("${flowstate.http.max-response-bytes}") int maxResponseBytes, Accounts accounts, Limits limits) {
		this(json, timeout, maxResponseBytes, accounts, limits::mayReachPrivateNetwork);
	}

	/** Reaches any address: for tests, and wherever there is only the owner. */
	public HttpStep(JsonMapper json, Duration timeout, int maxResponseBytes, Accounts accounts) {
		this(json, timeout, maxResponseBytes, accounts, () -> true);
	}

	private HttpStep(JsonMapper json, Duration timeout, int maxResponseBytes, Accounts accounts,
			BooleanSupplier mayReachPrivate) {
		this.guarded = new GuardedClient(timeout, maxResponseBytes);
		this.mayReachPrivate = mayReachPrivate;
		this.accounts = accounts;
		this.json = json;
		this.timeout = timeout;
		this.maxResponseBytes = maxResponseBytes;
	}

	@Override
	public String type() {
		return "http";
	}

	@Override
	public StepInfo info() {
		return new StepInfo("HTTP request", "Call a web address", List.of(
				new Field("method", "Method", Kind.CHOICE, false, "Left empty: POST with a body, GET without.", "",
						List.of("GET", "POST", "PUT", "PATCH", "DELETE")),
				Field.of("url", "URL", Kind.TEXT, true, "The host must be written out; data may only follow it.",
						"https://api.example.com/orders/{{trigger.body.id}}"),
				Field.of("connection", "Connection", Kind.CONNECTION, false,
						"Signs the request in to an app you connected. Sent only to that app's hosts.", ""),
				Field.of("headers", "Headers", Kind.PAIRS, false, "", ""),
				Field.of("body", "Body", Kind.VALUE, false, "Text, or JSON to send data.",
						"{\"email\": \"{{trigger.body.email}}\"}"),
				Field.of("undo", "Undo request", Kind.UNDO, false,
						"Sent only if you undo a run. It can read this step's answer as {{output.body.id}}.", "")),
				false);
	}

	@Override
	public boolean allowsSecrets() {
		return true;
	}

	@Override
	public void validate(Map<String, Object> config) {
		Settings.only(config, "method", "url", "connection", "headers", "body", "undo");
		if (config.get("undo") != null) {
			validateUndo(config.get("undo"));
		}
		Settings.require(config, "url");
		if (!(config.get("url") instanceof String url) || !FIXED_START.matcher(url).lookingAt()) {
			throw new IllegalArgumentException(
					"'url' must start with http:// or https:// and a host written out in full");
		}
		if (config.get("headers") != null && !(config.get("headers") instanceof Map)) {
			throw new IllegalArgumentException("'headers' must be names and values");
		}
		if (config.get("connection") != null) {
			checkConnection(config, URI.create(start(url)));
		}
	}

	/** The same rules as the request itself. */
	private void validateUndo(Object written) {
		if (!(written instanceof Map<?, ?>)) {
			throw new IllegalArgumentException("'undo' must be a request");
		}
		@SuppressWarnings("unchecked")
		var undo = (Map<String, Object>) written;
		try {
			Settings.only(undo, "method", "url", "connection", "headers", "body");
			// no default: the wrong method could do the thing a second time
			Settings.require(undo, "method", "url");
			validate(undo);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("undo: " + e.getMessage());
		}
	}

	/** An undo request as it can be shown and kept: secrets are left out. */
	public record Shown(String method, String url, String body) {
	}

	private static final String HIDDEN = "__secret__";

	/** Works out what would be sent, without sending it. */
	public Shown describe(Map<String, Object> config, Function<String, Object> data) {
		validate(config);
		Function<String, Object> masked = root -> {
			var value = data.apply(root);
			return root.equals("secret") && value instanceof Map<?, ?> all ? mask(all) : value;
		};
		var url = url((String) config.get("url"), masked, true);
		var body = config.get("body") == null ? null : Template.renderTree(config.get("body"), masked);
		var text = body == null ? null : body instanceof String written ? written : json.writeValueAsString(body);
		// it would be sent as written here, not as the value that was taken out of the history
		if ((url + " " + text).contains("[secret]") || url.contains("%5Bsecret%5D")) {
			throw new IllegalArgumentException("it needs a value that was hidden from the run history");
		}
		return new Shown(method(config, body), url.replace(HIDDEN, "[secret]"),
				text == null ? null : text.replace(HIDDEN, "[secret]"));
	}

	/**
	 * Sends an undo request. {@link NotDone} and {@link ReconnectNeeded} mean that nothing was changed at
	 * the other end; any other failure leaves that open.
	 */
	public Object undo(StepContext context) throws Exception {
		return execute(context, true).output();
	}

	/** The request had no effect: it never left, or the other end refused it. */
	public static class NotDone extends IOException {
		NotDone(String message) {
			super(message);
		}
	}

	private static Map<String, Object> mask(Map<?, ?> all) {
		return new java.util.AbstractMap<>() {
			@Override
			public boolean containsKey(Object key) {
				return all.containsKey(key);
			}

			@Override
			public Object get(Object key) {
				return all.containsKey(key) ? HIDDEN : null;
			}

			@Override
			public java.util.Set<Entry<String, Object>> entrySet() {
				return java.util.Set.of();
			}
		};
	}

	private static String method(Map<String, Object> config, Object body) {
		return config.get("method") == null ? (body == null ? "GET" : "POST")
				: String.valueOf(config.get("method")).toUpperCase(Locale.ROOT);
	}

	/** @param uri where the request goes: the credentials may not go just anywhere */
	private void checkConnection(Map<String, Object> config, URI uri) {
		var name = String.valueOf(config.get("connection"));
		var permit = accounts.permit(name);
		if (!permit.origins().contains(Origins.of(uri))) {
			throw new IllegalArgumentException("the connection " + name + " may only be used with "
					+ String.join(", ", permit.origins()));
		}
		if (config.get("headers") instanceof Map<?, ?> headers && headers.keySet().stream()
				.anyMatch(header -> permit.header().equalsIgnoreCase(String.valueOf(header)))) {
			throw new IllegalArgumentException("the connection " + name + " already sets the header " + permit.header());
		}
	}

	/** Scheme, host and port. */
	private static String start(String url) {
		var start = FIXED_START.matcher(url);
		start.lookingAt();
		return start.group();
	}

	@Override
	public StepResult run(StepContext context) throws Exception {
		return execute(context, false);
	}

	private StepResult execute(StepContext context, boolean strict) throws Exception {
		var sent = new boolean[1];
		// collects each secret as it is read, to remove it from whatever is kept
		var secrets = new ArrayList<String>();
		Function<String, Object> data = root -> {
			var value = context.data().apply(root);
			if (root.equals("secret") && value instanceof Map<?, ?> all) {
				return watch(all, secrets);
			}
			return value;
		};
		try {
			return StepResult.of(redactTree(send(context.config(), data, secrets, strict, sent), secrets));
		}
		catch (ReconnectNeeded e) {
			throw e;
		}
		catch (Exception e) {
			// a new exception without the cause, so that neither history nor the log can hold a secret
			var message = e instanceof IllegalArgumentException || e instanceof IOException
					? e.getMessage() : e.toString();
			var safe = redact(String.valueOf(message), secrets);
			// cut only after the secrets are gone, or part of one could be left at the end
			var preview = safe.length() > ERROR_PREVIEW_CHARS ? safe.substring(0, ERROR_PREVIEW_CHARS) : safe;
			throw !sent[0] || e instanceof NotDone ? new NotDone(preview) : new IOException(preview);
		}
	}

	private Map<String, Object> send(Map<String, Object> config, Function<String, Object> data,
			List<String> secrets, boolean strict, boolean[] sent) throws Exception {
		validate(config);
		var uri = uri((String) config.get("url"), data, strict);
		var body = config.get("body") == null ? null : Template.renderTree(config.get("body"), data);
		var method = method(config, body);

		var request = HttpRequest.newBuilder(uri).timeout(timeout);
		var hasContentType = false;
		if (config.get("headers") instanceof Map<?, ?> headers) {
			for (var header : headers.entrySet()) {
				var name = String.valueOf(header.getKey());
				hasContentType |= name.equalsIgnoreCase("Content-Type");
				request.header(name, Template.asText(Template.renderTree(header.getValue(), data)));
			}
		}
		if (body != null && !(body instanceof String) && !hasContentType) {
			request.header("Content-Type", "application/json");
		}
		var written = body == null ? null : body instanceof String text ? text : json.writeValueAsString(body);
		var bytes = written == null ? null : written.getBytes(StandardCharsets.UTF_8);
		request.method(method, bytes == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofByteArray(bytes));

		Answer response;
		if (config.get("connection") == null) {
			var built = request.build();
			sent[0] = true;
			response = exchange(built, bytes);
		}
		else {
			checkConnection(config, uri);
			var name = String.valueOf(config.get("connection"));
			var access = accounts.access(name);
			var signed = signedIn(request, access, secrets);
			sent[0] = true;
			response = exchange(signed, bytes);
			// refused before its time: a request that was not let in did nothing, so it can be sent again
			var other = response.status() == 401 ? accounts.renewed(name, access) : Optional.<Access>empty();
			if (other.isPresent()) {
				response = exchange(signedIn(request, other.get(), secrets), bytes);
			}
		}
		var text = new String(response.body(), StandardCharsets.UTF_8);
		var status = response.status();
		if (status < 200 || status >= 300) {
			var message = "HTTP %d from %s: %s".formatted(status, uri.getHost(), text);
			// a refusal of the request itself; after a timeout or a server error it may have acted
			throw status >= 400 && status < 500 && status != 408 ? new NotDone(message) : new IOException(message);
		}
		Object answer = text;
		if (response.contentType().contains("json") && !text.isBlank()) {
			try {
				answer = json.readValue(text, Object.class);
			}
			catch (JacksonException e) {
				// not what it claimed to be: keep it as text
			}
		}
		return Map.of("status", status, "body", answer == null ? "" : answer);
	}

	private static HttpRequest signedIn(HttpRequest.Builder request, Access access, List<String> secrets) {
		secrets.add(access.secret());
		return request.copy().setHeader(access.header(), access.value()).build();
	}

	record Answer(int status, byte[] body, String contentType) {
	}

	private Answer exchange(HttpRequest request, byte[] body) throws Exception {
		if (!mayReachPrivate.getAsBoolean()) {
			try {
				return guarded.send(request, body);
			}
			catch (GuardedClient.Refused | ConnectException
					| org.apache.hc.client5.http.ConnectTimeoutException e) {
				throw new NotDone(e.getMessage());
			}
			catch (IOException e) {
				throw new IOException("request failed: " + e.getMessage());
			}
		}
		var sending = client.sendAsync(request, info -> new Capped(maxResponseBytes));
		try {
			// the request's own timeout ends at the headers; this one covers the body too
			var response = sending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
			return new Answer(response.statusCode(), response.body(),
					response.headers().firstValue("Content-Type").orElse(""));
		}
		catch (TimeoutException e) {
			sending.cancel(true);
			throw new IOException("no answer within " + timeout.toMillis() + " ms");
		}
		catch (ExecutionException e) {
			if (e.getCause() instanceof ConnectException || e.getCause() instanceof HttpConnectTimeoutException) {
				throw new NotDone("could not connect: " + e.getCause());
			}
			for (var cause = e.getCause(); cause != null; cause = cause.getCause()) {
				if (cause instanceof TooLarge) {
					throw new IOException(cause.getMessage());
				}
			}
			throw new IOException("request failed: " + e.getCause());
		}
	}

	/** Values from the event are percent-encoded; secrets are the owner's and go in as they are. */
	private static URI uri(String template, Function<String, Object> data, boolean strict) {
		var uri = URI.create(url(template, data, strict));
		if (uri.getHost() == null) {
			throw new IllegalArgumentException("'url' has no valid host");
		}
		if (uri.getPath() != null && DOT_SEGMENT.matcher(uri.getPath()).find()) {
			throw new IllegalArgumentException("'url' must not contain . or .. as a path part");
		}
		return uri;
	}

	/** @param strict refuse an empty value, which would quietly shorten the address */
	private static String url(String template, Function<String, Object> data, boolean strict) {
		var start = FIXED_START.matcher(template);
		start.lookingAt();
		return start.group() + Template.parse(template.substring(start.end())).renderText(data, (path, text) -> {
			if (strict && text.isEmpty()) {
				throw new IllegalArgumentException("a value in the address is empty");
			}
			return !path.isEmpty() && path.getFirst().equals("secret") ? text
					: URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
		});
	}

	private static Map<String, Object> watch(Map<?, ?> all, List<String> used) {
		return new java.util.AbstractMap<>() {
			@Override
			public boolean containsKey(Object key) {
				return all.containsKey(key);
			}

			@Override
			public Object get(Object key) {
				var value = all.get(key);
				if (value != null) {
					used.add(value.toString());
				}
				return value;
			}

			@Override
			public java.util.Set<Entry<String, Object>> entrySet() {
				return java.util.Set.of();
			}
		};
	}

	private static Object redactTree(Object tree, List<String> secrets) {
		return Template.mapStrings(tree, text -> redact(text, secrets), text -> redact(text, secrets));
	}

	private static String redact(String text, List<String> secrets) {
		for (var secret : secrets) {
			if (!secret.isEmpty()) {
				text = text.replace(secret, "[secret]");
			}
		}
		return text;
	}

	private static final class TooLarge extends RuntimeException {
		TooLarge(int limit) {
			super("the answer is larger than " + limit + " bytes");
		}
	}

	/** Collects the body, giving up as soon as it passes the limit. */
	private static final class Capped implements HttpResponse.BodySubscriber<byte[]> {

		private final HttpResponse.BodySubscriber<byte[]> all = HttpResponse.BodySubscribers.ofByteArray();
		private final int limit;
		private Flow.Subscription subscription;
		private long size;
		private boolean refused;

		Capped(int limit) {
			this.limit = limit;
		}

		@Override
		public void onSubscribe(Flow.Subscription subscription) {
			this.subscription = subscription;
			all.onSubscribe(subscription);
		}

		@Override
		public void onNext(List<ByteBuffer> buffers) {
			if (refused) {
				return;
			}
			size += buffers.stream().mapToLong(ByteBuffer::remaining).sum();
			if (size > limit) {
				refused = true;
				subscription.cancel();
				all.onError(new TooLarge(limit));
				return;
			}
			all.onNext(buffers);
		}

		@Override
		public void onError(Throwable error) {
			all.onError(error);
		}

		@Override
		public void onComplete() {
			if (!refused) {
				all.onComplete();
			}
		}

		@Override
		public CompletionStage<byte[]> getBody() {
			return all.getBody();
		}
	}
}
