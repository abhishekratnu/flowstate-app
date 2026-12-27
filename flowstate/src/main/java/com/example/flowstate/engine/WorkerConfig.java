package com.example.flowstate.engine;

import java.time.Duration;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;

@Configuration(proxyBeanMethods = false)
class WorkerConfig {

	@Bean
	Task<Void> runWorkflowTask(Engine engine, RunStore runs, TransactionTemplate transaction,
			ApplicationEventPublisher events) {
		return Tasks.custom(RunJob.TASK)
				// only reached if the engine itself fails, such as when the database is unreachable
				.onFailure(new FailureHandler.OnFailureRetryLater<>(Duration.ofMinutes(1)))
				// a job left behind by a stopped process is picked up again
				.onDeadExecutionRevive()
				.execute((instance, context) -> {
					var outcome = engine.execute(Long.parseLong(instance.getId()));
					return (complete, operations) -> {
						switch (outcome) {
							case Engine.Done done -> operations.remove();
							case Engine.RunAgainAfter again ->
								operations.reschedule(complete, Instant.now().plus(again.delay()));
							// together, so that a replay never finds the old job still there
							case Engine.Park park -> transaction.executeWithoutResult(status -> {
								runs.setStatus(park.runId(), "parked");
								operations.remove();
								events.publishEvent(new RunParked(park.runId()));
							});
						}
					};
				});
	}
}
