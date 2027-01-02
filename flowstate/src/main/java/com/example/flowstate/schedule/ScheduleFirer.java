package com.example.flowstate.schedule;

import com.example.flowstate.user.CurrentUser;
import java.time.Clock;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.limits.LimitReached;
import com.example.flowstate.workflow.Schedules;
import com.example.flowstate.workflow.WorkflowStore;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns each time that has come into an event, taken in like any other. The event, its run, its job and
 * the next time are saved together, so a restart neither loses a run nor starts one twice. Times missed
 * while the server was down are made up by a single run.
 */
@Component
public class ScheduleFirer {

	private static final Logger LOG = LoggerFactory.getLogger(ScheduleFirer.class);

	private final Schedules schedules;
	private final WorkflowStore workflows;
	private final EventIntake intake;
	private final TransactionTemplate transaction;
	private final JsonMapper json;
	private final Clock clock;
	private final CurrentUser user;

	ScheduleFirer(Schedules schedules, WorkflowStore workflows, EventIntake intake, TransactionTemplate transaction,
			JsonMapper json, Clock clock, CurrentUser user) {
		this.user = user;
		this.schedules = schedules;
		this.workflows = workflows;
		this.intake = intake;
		this.transaction = transaction;
		this.json = json;
		this.clock = clock;
	}

	@Scheduled(initialDelayString = "${flowstate.schedule.check-every}",
			fixedDelayString = "${flowstate.schedule.check-every}")
	public void fireDue() {
		var now = clock.instant();
		for (var id : schedules.due(now)) {
			try {
				var owner = workflows.ownerOf(id);
				if (owner.isEmpty()) {
					schedules.remove(id);
					continue;
				}
				user.<Void, RuntimeException>as(owner.get(), () -> {
					transaction.executeWithoutResult(status -> fire(id, now));
					return null;
				});
			}
			catch (RuntimeException e) {
				// it stays due, and the others still run
				LOG.error("could not start scheduled workflow {}", id, e);
			}
		}
	}

	private void fire(long id, Instant now) {
		var due = schedules.claim(id, now).orElse(null);
		if (due == null) {
			return;
		}
		var workflow = workflows.find(id).filter(found -> found.enabled() && found.trigger().isSchedule()).orElse(null);
		if (workflow == null) {
			schedules.remove(id);
			return;
		}
		var trigger = workflow.trigger();
		try {
			intake.accept(workflow, "schedule." + due, json.writeValueAsBytes(trigger.event(due)));
		}
		catch (LimitReached e) {
			// this time is missed, and the next one still comes
			LOG.warn("scheduled workflow {}: {}", id, e.getMessage());
		}
		trigger.next(now).ifPresentOrElse(next -> schedules.moveTo(id, next), () -> schedules.remove(id));
	}
}
