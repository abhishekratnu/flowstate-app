package com.example.flowstate.engine.steps;

import static com.example.flowstate.engine.steps.Contexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SimpleStepsTest {

	@Test
	void setBuildsItsOutputFromTheConfig() {
		var result = new SetStep().run(context(Map.of("who", "{{trigger.body.name}}", "fixed", 1), Map.of("name", "Ada")));

		assertThat(result.output()).isEqualTo(Map.of("who", "Ada", "fixed", 1));
	}

	@Test
	void logWritesTheRenderedMessage() {
		var result = new LogStep().run(context(Map.of("message", "hello {{trigger.body.name}}"), Map.of("name", "Ada")));

		assertThat(result.output()).isEqualTo(Map.of("message", "hello Ada"));
	}

	@Test
	void filterStopsOnlyWhenTheConditionIsFalse() {
		var filter = new FilterStep();
		var config = Map.<String, Object>of("when", "{{equals(trigger.body.type, 'order')}}");

		assertThat(filter.run(context(config, Map.of("type", "order"))).stops()).isFalse();
		assertThat(filter.run(context(config, Map.of("type", "refund"))).stops()).isTrue();
	}

	@Test
	void filterRefusesAConditionThatIsNotTrueOrFalse() {
		assertThatThrownBy(() -> new FilterStep().run(context(Map.of("when", "{{trigger.body.type}}"),
				Map.of("type", "order")))).hasMessageContaining("true or false");
	}

	@Test
	void delayAsksToWait() {
		assertThat(new DelayStep().run(context(Map.of("for", "10m"), Map.of())).waitFor())
				.isEqualTo(Duration.ofMinutes(10));
	}

	@Test
	void delayHasALimit() {
		assertThatThrownBy(() -> new DelayStep().validate(Map.of("for", "31d"))).hasMessageContaining("30 days");
		assertThatThrownBy(() -> new DelayStep().validate(Map.of("for", "soon"))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new DelayStep().validate(Map.of())).hasMessageContaining("for");
	}

	@Test
	void unknownSettingsAreRefused() {
		assertThatThrownBy(() -> new FilterStep().validate(Map.of("when", "{{true}}", "wehn", 1)))
				.hasMessageContaining("wehn");
	}
}
