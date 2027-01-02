package com.example.flowstate.undo;

import com.example.flowstate.user.CurrentUser;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.limits.Limits;
import java.time.Duration;

import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class UndoConfig {

	/** One job per run being undone. */
	static final TaskDescriptor<Void> TASK = TaskDescriptor.of("undo-run");

	@Bean
	Task<Void> undoRunTask(Undoer undoer, UndoStore store, TransactionTemplate transaction, RunStore runs,
			CurrentUser user, Limits limits) {
		return Tasks.custom(TASK)
				.onFailure(new FailureHandler.OnFailureRetryLater<>(Duration.ofMinutes(1)))
				// safe to pick up again: what was being sent is found marked, and left to the owner
				.onDeadExecutionRevive()
				.execute((instance, context) -> {
					var runId = Long.parseLong(instance.getId());
					var owner = runs.ownerOfRun(runId);
					if (owner.isPresent() && limits.suspended(owner.get())) {
						return (complete, operations) -> operations.reschedule(complete,
								java.time.Instant.now().plus(Duration.ofHours(1)));
					}
					// gone with its account
					var status = owner.isEmpty() ? "done" : user.as(owner.get(), () -> undoer.work(runId));
					// together, so that whoever sees it stopped can queue it again
					return (complete, operations) -> transaction.executeWithoutResult(tx -> {
						store.status(runId, status);
						operations.remove();
					});
				});
	}
}
