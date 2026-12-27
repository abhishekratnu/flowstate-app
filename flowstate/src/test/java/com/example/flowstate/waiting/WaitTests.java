package com.example.flowstate.waiting;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;
import com.example.flowstate.workflow.WorkflowDraft;

/** A signed sender and a workflow that waits, for the tests of waiting. */
public final class WaitTests {

	public static final String SECRET = "whsec_dGVzdC1vbmx5LXNlY3JldC1udW1iZXItb25lISE=";

	private WaitTests() {
	}

	/** wait for a payment with the order's order_id, then record "thanks" or "remind" */
	public static WorkflowDraft invoice(String name, String timeout, Node... first) {
		var nodes = new java.util.ArrayList<>(List.of(first));
		nodes.add(new Node("payment", "wait", Map.of("secret-env", "PAY_WEBHOOK_SECRET", "match", "data.order_id",
				"equals", "{{trigger.body.order_id}}", "timeout", timeout)));
		nodes.add(new Node("thanks", "record"));
		nodes.add(new Node("remind", "record"));
		var edges = new java.util.ArrayList<Edge>();
		for (int i = 0; i < first.length; i++) {
			edges.add(new Edge(first[i].id(), i + 1 < first.length ? first[i + 1].id() : "payment"));
		}
		edges.add(new Edge("payment", "thanks", "received"));
		edges.add(new Edge("payment", "remind", "timeout"));
		return new WorkflowDraft(name, "generic", "PAY_WEBHOOK_SECRET", nodes, edges);
	}

	public static String address(Graph graph) {
		return (String) graph.nodes().stream().filter(node -> node.type().equals("wait")).findFirst().orElseThrow()
				.config().get("address");
	}

	public static String payment(Object orderId) {
		return "{\"data\":{\"order_id\":" + (orderId instanceof String text ? "\"" + text + "\"" : orderId)
				+ ",\"amount\":250}}";
	}

	public static int send(int port, String address, String body) {
		return send(port, address, "evt_" + UUID.randomUUID(), body, SECRET, Instant.now());
	}

	public static int send(int port, String address, String id, String body, String secret, Instant signedAt) {
		try (var client = HttpClient.newHttpClient()) {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(Base64.getDecoder().decode(secret.substring(6)), "HmacSHA256"));
			var time = Long.toString(signedAt.getEpochSecond());
			mac.update((id + "." + time + ".").getBytes(StandardCharsets.UTF_8));
			var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/hooks/" + address))
					.header("webhook-id", id)
					.header("webhook-timestamp", time)
					.header("webhook-signature",
							"v1," + Base64.getEncoder().encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8))))
					.POST(HttpRequest.BodyPublishers.ofString(body))
					.build();
			return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
		}
		catch (GeneralSecurityException | IOException | InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}

	public static void await(BooleanSupplier condition) {
		var deadline = Instant.now().plus(Duration.ofSeconds(15));
		while (!condition.getAsBoolean()) {
			assertThat(Instant.now()).as("gave up waiting").isBefore(deadline);
			try {
				Thread.sleep(20);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}
}
