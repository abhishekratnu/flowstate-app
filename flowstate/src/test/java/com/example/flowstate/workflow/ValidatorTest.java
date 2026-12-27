package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.example.flowstate.connectors.generic.GenericConnector;
import com.example.flowstate.engine.steps.FilterStep;
import com.example.flowstate.connection.Accounts;
import com.example.flowstate.engine.steps.HttpStep;
import com.example.flowstate.engine.steps.LogStep;
import com.example.flowstate.engine.steps.SetStep;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;

import tools.jackson.databind.json.JsonMapper;

class ValidatorTest {

	private static final Map<String, String> ENV = Map.of("SECRET", "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw",
			"BAD_SECRET", "nonsense", "FLOWSTATE_SECRET_TOKEN", "t");

	private final Validator validator = new Validator(List.of(new GenericConnector(Clock.systemUTC())),
			List.of(new LogStep(), new SetStep(), new FilterStep(),
					new HttpStep(JsonMapper.builder().build(), Duration.ofSeconds(1), 1000, Accounts.NONE)),
			ENV::get);

	@Test
	void aSoundWorkflowHasNoProblems() {
		var draft = draft(List.of(new Node("a", "set", Map.of("x", "{{trigger.body.x}}")),
				new Node("b", "http", Map.of("url", "https://example.com/{{steps.a.x}}", "body", "{{secret.TOKEN}}"))),
				List.of(new Edge("a", "b")));

		assertThat(validator.check(draft)).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"nope|{}|unknown step type",
			"set|{'a': '{{nope(1)}}'}|nope",
			"set|{'a': '{{other.x}}'}|other",
			"set|{'a': '{{secret.TOKEN}}'}|secret",
			"http|{'url': 'https://a.example/', 'body': '{{secret.UNSET}}'}|FLOWSTATE_SECRET_UNSET",
			"filter|{}|when",
			"http|{'url': '{{trigger.body.url}}'}|host" })
	void namesTheNodeThatIsWrong(String type, String config, String message) {
		@SuppressWarnings("unchecked")
		Map<String, Object> settings = JsonMapper.builder().build().readValue(config.replace('\'', '"'), Map.class);
		var draft = draft(List.of(new Node("fine", "log"), new Node("broken", type, settings)),
				List.of(new Edge("fine", "broken")));

		assertThat(validator.check(draft)).singleElement().satisfies(problem -> {
			assertThat(problem.node()).isEqualTo("broken");
			assertThat(problem.message()).contains(message);
		});
	}

	@Test
	void reportsEveryProblemAtOnce() {
		var draft = new WorkflowDraft(" ", "nope", "UNSET",
				List.of(new Node("a", "filter"), new Node("b", "nope")), List.of());

		assertThat(validator.check(draft)).extracting(Validator.Problem::node).containsExactly(null, null, null, "a", "b");
	}

	@Test
	void aStepCanOnlyReadStepsThatLeadToIt() {
		var sibling = draft(List.of(new Node("a", "log"), new Node("b", "log"),
				new Node("c", "set", Map.of("x", "{{steps.b.message}}"))), List.of(new Edge("a", "c")));

		assertThat(validator.check(sibling)).singleElement().extracting(Validator.Problem::node).isEqualTo("c");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"a b|c|letters",
			"a|a|twice" })
	void badIds(String first, String second, String message) {
		var draft = draft(List.of(new Node(first, "log"), new Node(second, "log")), List.of());

		assertThat(validator.check(draft)).extracting(Validator.Problem::message)
				.anyMatch(text -> text.contains(message));
	}

	@Test
	void edgesMustJoinKnownNodesAndNotGoRound() {
		var nodes = List.of(new Node("a", "log"), new Node("b", "log"));

		assertThat(validator.check(draft(nodes, List.of(new Edge("a", "x"))))).singleElement()
				.extracting(Validator.Problem::message).asString().contains("x");
		assertThat(validator.check(draft(nodes, List.of(new Edge("a", "b"), new Edge("b", "a"))))).singleElement()
				.extracting(Validator.Problem::message).asString().contains("cycle");
	}

	@Test
	void needsAStepAndAUsableSecret() {
		assertThat(validator.check(draft(List.of(), List.of()))).singleElement()
				.extracting(Validator.Problem::message).asString().contains("at least one step");
		assertThat(validator.check(new WorkflowDraft("n", "generic", "BAD_SECRET",
				List.of(new Node("a", "log")), List.of()))).hasSize(1);
	}

	private static WorkflowDraft draft(List<Node> nodes, List<Edge> edges) {
		return new WorkflowDraft("example", "generic", "SECRET", nodes, edges);
	}
}
