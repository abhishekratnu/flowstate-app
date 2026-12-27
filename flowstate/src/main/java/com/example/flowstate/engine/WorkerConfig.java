package com.example.flowstate.engine;

import java.time.Duration;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.flowstate.connection.ConnectionStore;
import com.example.flowstate.waiting.Waits;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;

@Configuration(proxyBeanMethods = false)
class WorkerConfig {

	@Bean
	Task<Void> runWorkflowTask(Engine engine, RunStore runs, ConnectionStore connections, Waits waits, TransactionTemplate transaction,
			ApplicationEventPublisher events) {
		return Tasks.custom(RunJob.TASK)
				// only reached if the engine itself fails, such as when the database is unreachable
				.onFailure(new FailureHandler.OnFailureRetryLater<>(Duration.ofMinutes(1)))
				// a job left behind by a stopped process is picked up again
				.onDeadExecutionRevive()
				.execute((instance, context) -> {
					var outcome = engine.execute(Long.parseLong(instance.getId()));
					// together, so that a replay or a reconnect never finds the job and the run at odds
					return (complete, operations) -> transaction.executeWithoutResult(status -> {
						if (!outcome.heldBy().isEmpty() && connections.anyReady(outcome.heldBy())) {
							// reconnected while the steps were running, so nothing else will wake this run
							operations.reschedule(complete, Instant.now());
							return;
						}
						if (outcome instanceof Engine.RunAgainAfter && waits.hasArrived(Long.parseLong(instance.getId()))) {
							// an event came while the steps were running
							operations.reschedule(complete, Instant.now());
							return;
						}
						switch (outcome) {
							case Engine.Done done -> operations.remove();
							case Engine.RunAgainAfter again ->
								operations.reschedule(complete, Instant.now().plus(again.delay()));
							case Engine.Pause pause -> {
								runs.setStatus(pause.runId(), "paused");
								operations.remove();
							}
							case Engine.Park park -> {
								runs.setStatus(park.runId(), "parked");
								operations.remove();
								events.publishEvent(new RunParked(park.runId()));
							}
						}
					});
				});
	}
}
