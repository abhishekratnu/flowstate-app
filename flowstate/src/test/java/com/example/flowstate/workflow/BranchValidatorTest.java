package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.example.flowstate.connectors.generic.GenericConnector;
import com.example.flowstate.engine.steps.IfStep;
import com.example.flowstate.engine.steps.LogStep;
import com.example.flowstate.engine.steps.LoopStep;
import com.example.flowstate.engine.steps.SetStep;
import com.example.flowstate.engine.steps.SwitchStep;
import com.example.flowstate.workflow.Graph.Edge;
import com.example.flowstate.workflow.Graph.Node;

class BranchValidatorTest {

	private final Validator validator = new Validator(List.of(new GenericConnector(Clock.systemUTC())),
			List.of(new LogStep(), new SetStep(), new IfStep(), new SwitchStep(), new LoopStep()),
			Map.of("SECRET", "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw")::get);

	private static final Node IF = new Node("if", "if", Map.of("when", "{{true}}"));
	private static final Node LOOP = new Node("loop", "loop", Map.of("over", "{{trigger.body}}"));

	@Test
	void arrowsMustLeaveFromAnExitTheStepHas() {
		var nodes = List.of(IF, new Node("a", "log"));

		assertThat(validator.check(draft(nodes, List.of(new Edge("if", "a", "true"))))).isEmpty();
		assertThat(validator.check(draft(nodes, List.of(new Edge("if", "a", "error"))))).isEmpty();
		assertThat(messages(nodes, List.of(new Edge("if", "a")))).singleElement().asString().contains("exit");
		assertThat(messages(nodes, List.of(new Edge("if", "a", "maybe")))).singleElement().asString().contains("maybe");
	}

	@Test
	void aSwitchNeedsDistinctCasesThatAreNotReserved() {
		for (var cases : List.of(List.of(), List.of("a", "a"), List.of("default"), List.of("error"))) {
			var nodes = List.of(new Node("s", "switch", Map.of("value", "x", "cases", cases)));
			assertThat(validator.check(draft(nodes, List.of()))).as("%s", cases).isNotEmpty();
		}
	}

	@Test
	void loopDataIsOnlyReadableInsideTheLoop() {
		var inside = new Node("in", "set", Map.of("x", "{{loop.item}}"));
		var outside = new Node("out", "set", Map.of("x", "{{loop.item}}"));

		assertThat(validator.check(draft(List.of(LOOP, inside), List.of(new Edge("loop", "in", "each"))))).isEmpty();
		assertThat(validator.check(draft(List.of(LOOP, outside), List.of(new Edge("loop", "out")))))
				.singleElement().extracting(Validator.Problem::node).isEqualTo("out");
	}

	@Test
	void nothingOutsideALoopCanLeadIntoIt() {
		var nodes = List.of(LOOP, new Node("a", "log"), new Node("b", "log"));

		assertThat(messages(nodes, List.of(new Edge("loop", "a", "each"), new Edge("b", "a"))))
				.singleElement().asString().contains("loop");
		assertThat(messages(nodes, List.of(new Edge("loop", "a", "each"), new Edge("loop", "a"))))
				.singleElement().asString().contains("loop");
	}

	@Test
	void loopsCannotBeNested() {
		var inner = new Node("inner", "loop", Map.of("over", "{{loop.item}}"));

		assertThat(messages(List.of(LOOP, inner), List.of(new Edge("loop", "inner", "each"))))
				.singleElement().asString().contains("inside another");
	}

	@Test
	void aLoopLimitHasABound() {
		var node = new Node("l", "loop", Map.of("over", "{{trigger.body}}", "limit", 100_000));

		assertThat(messages(List.of(node), List.of())).singleElement().asString().contains("limit");
	}

	private List<String> messages(List<Node> nodes, List<Edge> edges) {
		return validator.check(draft(nodes, edges)).stream().map(Validator.Problem::message).toList();
	}

	private static WorkflowDraft draft(List<Node> nodes, List<Edge> edges) {
		return new WorkflowDraft("example", "generic", "SECRET", nodes, edges);
	}
}
