package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;

class WorkflowFileTest {

	private static final String VALID = """
			workflows:
			  - name: example
			    hook-id: abcdefghijklmnopqrstuvwxyz0123456789
			    connector: generic
			    secret-env: SECRET
			    steps:
			      - id: build
			        type: set
			        with:
			          user_name: "{{trigger.body.name}}"
			          Content Type: [1, two]
			      - type: log
			""";

	@Test
	void aStepListBecomesAStraightLineAndSettingsStayAsWritten() {
		var draft = WorkflowFile.read(VALID).getFirst().toDraft();

		assertThat(draft.nodes()).extracting(Node::id).containsExactly("build", "step2");
		assertThat(draft.nodes().getFirst().config())
				.containsEntry("user_name", "{{trigger.body.name}}")
				.containsEntry("Content Type", List.of(1, "two"));
		assertThat(draft.edges()).containsExactly(new Edge("build", "step2"));
	}

	@Test
	void whatIsWrittenCanBeReadBack() {
		var graph = new Graph(List.of(
				new Node("a", "set", Map.of("text", "{{trigger.body}}", "yes", "no", "n", "007", "lines", "a\nb"),
						new Graph.Position(10, 20.5)),
				new Node("b", "log"), new Node("c", "log")), List.of(new Edge("a", "b"), new Edge("a", "c")));
		var workflow = new Workflow(1, "branching", "h".repeat(32), "generic", "SECRET", true, 3, graph);

		var read = WorkflowFile.read(WorkflowFile.write(List.of(workflow))).getFirst();

		assertThat(read.hookId()).isEqualTo(workflow.hookId());
		assertThat(read.enabled()).isTrue();
		assertThat(read.toDraft()).isEqualTo(
				new WorkflowDraft("branching", "generic", "SECRET", graph.nodes(), graph.edges()));
	}

	@Test
	void aStraightLineIsWrittenWithoutEdges() {
		var graph = Graph.line(List.of(new Workflow.Step("log"), new Workflow.Step("log")));

		assertThat(WorkflowFile.write(List.of(new Workflow(1, "n", "h".repeat(32), "generic", "S", false, 1, graph))))
				.doesNotContain("edges");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"secret-env: SECRET|secret: inline-value|secret",
			"workflows:|workflow:|no workflows",
			"\"{{trigger.body.name}}\"|{{trigger.body.name}}|quotes" })
	void badFilesAreRefused(String find, String replace, String message) {
		assertThatThrownBy(() -> WorkflowFile.read(VALID.replace(find, replace)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining(message);
	}

	@Test
	void namesMustNotRepeat() {
		var twice = VALID + VALID.substring(VALID.indexOf("  - name"));

		assertThatThrownBy(() -> WorkflowFile.read(twice)).hasMessageContaining("twice");
	}
}
