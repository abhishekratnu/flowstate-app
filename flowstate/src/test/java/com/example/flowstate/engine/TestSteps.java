package com.example.flowstate.engine;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Steps that tests can watch and break. */
@TestConfiguration(proxyBeanMethods = false)
public class TestSteps {

	/** Node IDs in the order they ran. */
	public static final List<String> RAN = new CopyOnWriteArrayList<>();
	/** How many more times the "flaky" step fails. */
	public static final AtomicInteger FAILURES_LEFT = new AtomicInteger();

	@Bean
	Step recordStep() {
		return step("record", context -> StepResult.of(Map.of("bytes", context.triggerBody().length)));
	}

	@Bean
	Step flakyStep() {
		return step("flaky", context -> {
			if (FAILURES_LEFT.getAndDecrement() > 0) {
				throw new IllegalStateException("flaky failed");
			}
			return StepResult.of(Map.of("ok", true));
		});
	}

	private static Step step(String type, java.util.function.Function<StepContext, StepResult> body) {
		return new Step() {
			@Override
			public String type() {
				return type;
			}

			@Override
			public void validate(Map<String, Object> config) {
			}

			@Override
			public StepResult run(StepContext context) {
				RAN.add(context.nodeId());
				return body.apply(context);
			}
		};
	}
}
