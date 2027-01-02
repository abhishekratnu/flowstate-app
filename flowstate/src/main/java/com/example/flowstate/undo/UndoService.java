package com.example.flowstate.undo;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.flowstate.engine.RunStore;

/** What the owner can do: look at what an undo would do, ask for it, and settle what it could not. */
@Service
public class UndoService {

	/**
	 * @param id null before the undo has been asked for
	 * @param state {@code cant}, {@code pending}, {@code sending}, {@code done}, {@code failed} or
	 * {@code unknown}
	 */
	public record Item(Long id, String node, int item, String state, String method, String url, String body,
			String note) {
	}

	public record Line(Instant at, String who, String what) {
	}

	/**
	 * @param available whether the run is over, so that it can be undone
	 * @param status null until asked for, then {@code queued}, {@code running}, {@code stopped} or
	 * {@code done}
	 */
	public record View(boolean available, String status, List<Item> items, List<Line> record) {
	}

	private final UndoStore store;
	private final UndoPlan plan;
	private final RunStore runs;
	private final SchedulerClient scheduler;

	UndoService(UndoStore store, UndoPlan plan, RunStore runs, SchedulerClient scheduler) {
		this.store = store;
		this.plan = plan;
		this.runs = runs;
		this.scheduler = scheduler;
	}

	/** Sends nothing. */
	@Transactional(readOnly = true)
	public View view(long runId) {
		var run = find(runId);
		var head = store.find(runId).orElse(null);
		if (head != null) {
			return new View(true, head.status(),
					store.actions(runId).stream()
							.map(a -> new Item(a.id(), a.node(), a.item(), a.status(), a.method(), a.url(), a.body(),
									a.note()))
							.toList(),
					store.records(runId).stream().map(e -> new Line(e.at(), e.who(), e.what())).toList());
		}
		var over = isOver(run.status());
		var items = !over ? List.<Item>of() : plan.items(run).stream()
				.map(i -> new Item(null, i.node(), i.item(), i.status(), i.method(), i.url(), i.body(), i.note()))
				.toList();
		return new View(over, null, items, List.of());
	}

	/** Asking a second time changes nothing. */
	@Transactional
	public void start(long runId, String who) {
		var run = find(runId);
		var status = store.lockRun(runId).orElseThrow();
		if (store.find(runId).isPresent()) {
			return;
		}
		if (!isOver(status)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "only a run that is over can be undone");
		}
		var items = plan.items(run);
		var requests = items.stream().filter(item -> item.status().equals("pending")).count();
		if (requests == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "there is nothing in this run that can be undone");
		}
		store.create(runId, who, items);
		store.record(runId, who, "asked for the undo of " + requests + (requests == 1 ? " request" : " requests"));
		schedule(runId);
	}

	/**
	 * Settles a request that failed or whose outcome is unknown, and goes on with the rest.
	 *
	 * @param sendAgain false to say it has been undone, or need not be
	 */
	@Transactional
	public void decide(long runId, long actionId, boolean sendAgain, String who) {
		// also refuses a run that is someone else's
		find(runId);
		if (!store.lock(runId).orElse("").equals("stopped")) {
			return;
		}
		var actions = store.actions(runId);
		var action = IntStream.range(0, actions.size()).mapToObj(actions::get)
				.filter(a -> a.id() == actionId && (a.status().equals("failed") || a.status().equals("unknown")))
				.findFirst()
				.orElse(null);
		if (action == null) {
			return;
		}
		store.move(runId, actionId, action.status(), sendAgain ? "pending" : "done",
				sendAgain ? null : "marked as done by " + who);
		store.record(runId, who, (sendAgain ? "asked to send again: " : "marked as done by hand: ")
				+ action.method() + " " + action.url());
		store.status(runId, "queued");
		schedule(runId);
	}

	private void schedule(long runId) {
		scheduler.scheduleIfNotExists(UndoConfig.TASK.instance(Long.toString(runId)).build(), Instant.now());
	}

	private RunStore.Run find(long runId) {
		return runs.find(runId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private static boolean isOver(String status) {
		return status.equals("succeeded") || status.equals("parked");
	}
}
