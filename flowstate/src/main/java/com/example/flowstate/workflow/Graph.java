package com.example.flowstate.workflow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import com.fasterxml.jackson.annotation.JsonInclude;

/** The shape of a workflow after its trigger: steps joined by edges, without cycles. */
public record Graph(List<Node> nodes, List<Edge> edges) {

	/** Where the editor draws a node. */
	public record Position(double x, double y) {
	}

	public record Node(String id, String type, Map<String, Object> config, Position position) {

		public Node {
			config = config == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(config));
		}

		public Node(String id, String type) {
			this(id, type, null, null);
		}

		public Node(String id, String type, Map<String, Object> config) {
			this(id, type, config, null);
		}
	}

	/** @param port the exit of {@code from} it leaves by, or null for the ordinary one */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Edge(String from, String to, String port) {

		public Edge(String from, String to) {
			this(from, to, null);
		}
	}

	/** The exit a loop's steps hang from. */
	public static final String EACH = "each";
	/** The exit taken when a step has failed for good. */
	public static final String ERROR = "error";

	public Graph {
		nodes = List.copyOf(nodes);
		edges = List.copyOf(edges);
		sort(nodes, edges);
	}

	/** Steps one after another. One without an id is named step1, step2 and so on by its place. */
	public static Graph line(List<Workflow.Step> steps) {
		var nodes = IntStream.range(0, steps.size())
				.mapToObj(i -> {
					var step = steps.get(i);
					return new Node(step.id() == null ? "step" + (i + 1) : step.id(), step.type(), step.with(),
							step.position());
				})
				.toList();
		var edges = IntStream.range(1, nodes.size())
				.mapToObj(i -> new Edge(nodes.get(i - 1).id(), nodes.get(i).id()))
				.toList();
		return new Graph(nodes, edges);
	}

	/** Every node, each after all the nodes that lead to it. The order is the same every time. */
	public List<Node> inOrder() {
		return sort(nodes, edges);
	}

	/** The steps a loop repeats: everything its "each" exit leads to. */
	public static Set<String> loopBody(String loop, List<Edge> edges) {
		var found = new LinkedHashSet<String>();
		var next = new ArrayList<String>();
		edges.stream().filter(e -> loop.equals(e.from()) && EACH.equals(e.port())).forEach(e -> next.add(e.to()));
		while (!next.isEmpty()) {
			var id = next.removeLast();
			if (!id.equals(loop) && found.add(id)) {
				edges.stream().filter(e -> id.equals(e.from())).forEach(e -> next.add(e.to()));
			}
		}
		return found;
	}

	private static List<Node> sort(List<Node> nodes, List<Edge> edges) {
		var waitingFor = new LinkedHashMap<String, Integer>();
		var byId = new HashMap<String, Node>();
		for (var node : nodes) {
			if (byId.put(node.id(), node) != null) {
				throw new IllegalArgumentException("node id used twice: " + node.id());
			}
			waitingFor.put(node.id(), 0);
		}
		for (var edge : edges) {
			for (var end : List.of(edge.from(), edge.to())) {
				if (!byId.containsKey(end)) {
					throw new IllegalArgumentException("edge refers to unknown node " + end);
				}
			}
			waitingFor.merge(edge.to(), 1, Integer::sum);
		}
		var sorted = new ArrayList<Node>();
		waitingFor.forEach((id, count) -> {
			if (count == 0) {
				sorted.add(byId.get(id));
			}
		});
		// the list grows while it is walked
		for (int i = 0; i < sorted.size(); i++) {
			var done = sorted.get(i).id();
			for (var edge : edges) {
				if (edge.from().equals(done) && waitingFor.merge(edge.to(), -1, Integer::sum) == 0) {
					sorted.add(byId.get(edge.to()));
				}
			}
		}
		if (sorted.size() != nodes.size()) {
			throw new IllegalArgumentException("the graph has a cycle");
		}
		return sorted;
	}
}
