package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;

class GraphTest {

	@Test
	void aStepListBecomesAStraightLine() {
		var graph = Graph.line(List.of(new Workflow.Step("log"), new Workflow.Step("log")));

		assertThat(graph.nodes()).containsExactly(new Node("step1", "log"), new Node("step2", "log"));
		assertThat(graph.edges()).containsExactly(new Edge("step1", "step2"));
	}

	@Test
	void everyNodeComesAfterAllThatLeadToIt() {
		var graph = new Graph(List.of(node("d"), node("c"), node("b"), node("a")),
				List.of(new Edge("a", "b"), new Edge("a", "c"), new Edge("b", "d"), new Edge("c", "d")));

		var order = graph.inOrder().stream().map(Node::id).toList();

		assertThat(order).startsWith("a").endsWith("d").hasSize(4);
	}

	@Test
	void cyclesAreRefused() {
		assertThatThrownBy(() -> new Graph(List.of(node("a"), node("b")),
				List.of(new Edge("a", "b"), new Edge("b", "a")))).hasMessageContaining("cycle");
	}

	@Test
	void edgesMustJoinKnownNodes() {
		assertThatThrownBy(() -> new Graph(List.of(node("a")), List.of(new Edge("a", "x"))))
				.hasMessageContaining("x");
	}

	@Test
	void nodeIdsMustBeUnique() {
		assertThatThrownBy(() -> new Graph(List.of(node("a"), node("a")), List.of())).hasMessageContaining("a");
	}

	private static Node node(String id) {
		return new Node(id, "log");
	}
}
