package com.example.flowstate.engine;

import com.example.flowstate.user.CurrentUser;
import java.time.Duration;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.flowstate.connection.ConnectionStore;
import com.example.flowstate.limits.FairShare;
import com.example.flowstate.limits.Limits;
import com.example.flowstate.waiting.Waits;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;

@Configuration(proxyBeanMethods = false)
class WorkerConfig {

	@Bean
	Task<Void> runWorkflowTask(Engine engine, RunStore runs, ConnectionStore connections, Waits waits, TransactionTemplate transaction,
			ApplicationEventPublisher events, CurrentUser user, Limits limits, FairShare share) {
		return Tasks.custom(RunJob.TASK)
				// only reached if the engine itself fails, such as when the database is unreachable
				.onFailure(new FailureHandler.OnFailureRetryLater<>(Duration.ofMinutes(1)))
				// a job left behind by a stopped process is picked up again
				.onDeadExecutionRevive()
				.execute((instance, context) -> {
					var eventId = Long.parseLong(instance.getId());
					// gone with its account, and then there is nothing to do
					var owner = runs.ownerOfEvent(eventId).orElse(null);
					if (owner == null) {
						return (complete, operations) -> operations.remove();
					}
					if (limits.suspended(owner)) {
						// kept, in case the account is restored
						return (complete, operations) -> operations.reschedule(complete,
								Instant.now().plus(Duration.ofHours(1)));
					}
					if (!share.start(owner)) {
						// to the back of the queue, so that others get their turn
						return (complete, operations) -> operations.reschedule(complete, Instant.now().plusSeconds(5));
					}
					// connections are looked up by name, so the whole run is carried out as its owner
					Engine.Outcome outcome;
					try {
						outcome = user.as(owner, () -> engine.execute(eventId));
					}
					finally {
						share.finish(owner);
					}
					// together, so that a replay or a reconnect never finds the job and the run at odds
					// what follows a parked run happens after the commit, so the transaction is inside too
					return (complete, operations) -> user.<Void, RuntimeException>as(owner, () -> {
						transaction.executeWithoutResult(status -> {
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
						return null;
					});
				});
	}
}
