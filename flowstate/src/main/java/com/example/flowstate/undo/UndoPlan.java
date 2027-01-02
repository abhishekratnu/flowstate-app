package com.example.flowstate.undo;

import com.example.flowstate.user.CurrentUser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.example.flowstate.connection.Accounts;
import com.example.flowstate.engine.RunStore;
import com.example.flowstate.engine.StepContext;
import com.example.flowstate.engine.StepRunner;
import com.example.flowstate.engine.steps.HttpStep;
import com.example.flowstate.workflow.Graph;

import tools.jackson.databind.json.JsonMapper;

/**
 * Works out what undoing a run would take, from what the run already keeps: its own copy of the
 * workflow, its event and its step results. So a later edit changes nothing, and nothing is copied.
 */
@Component
class UndoPlan {

	/** @param status {@code pending} if it can be sent, else {@code cant} with the reason in {@code note} */
	record Item(String node, int item, String status, String method, String url, String body, String note) {
	}

	private record Done(String node, int item, String type, String status, boolean handled, String output,
			String error, Long connection) {
	}

	private final JdbcClient jdbc;
	private final RunStore runs;
	private final StepRunner steps;
	private final HttpStep http;
	private final JsonMapper json;
	private final CurrentUser user;

	UndoPlan(JdbcClient jdbc, RunStore runs, StepRunner steps, HttpStep http, JsonMapper json, CurrentUser user) {
		this.user = user;
		this.jdbc = jdbc;
		this.runs = runs;
		this.steps = steps;
		this.http = http;
		this.json = json;
	}

	/** Every step that may have acted on something outside, the last one first. */
	List<Item> items(RunStore.Run run) {
		var rows = rows(run.id());
		var event = steps.parse(runs.triggerBody(run.eventId()));
		var items = new ArrayList<Item>();
		for (var row : rows) {
			if (row.type().equals("http") || row.type().equals("email") || steps.actsOutside(row.type())) {
				items.add(item(run, rows, event, row));
			}
		}
		return items;
	}

	private Item item(RunStore.Run run, List<Done> rows, Object event, Done row) {
		if (!row.status().equals("succeeded")) {
			return cant(row, "it did not succeed, so whether anything happened is unknown");
		}
		if (row.type().equals("email")) {
			return cant(row, "an email cannot be unsent");
		}
		if (!row.type().equals("http")) {
			return cant(row, "what it sent cannot be undone from here");
		}
		var node = node(run.graph(), row.node());
		if (!(node.config().get("undo") instanceof Map<?, ?>)) {
			return cant(row, "it has no undo request");
		}
		try {
			var context = context(run, rows, event, row, node);
			var shown = http.describe(context.config(), context.data());
			return new Item(row.node(), row.item(), "pending", shown.method(), shown.url(), shown.body(), null);
		}
		catch (RuntimeException e) {
			return cant(row, e.getMessage());
		}
	}

	/**
	 * What the undo request of one step is given.
	 *
	 * @throws IllegalArgumentException saying why it can no longer be sent
	 */
	StepContext context(RunStore.Run run, String nodeId, int item) {
		var rows = rows(run.id());
		var row = rows.stream().filter(found -> found.node().equals(nodeId) && found.item() == item)
				.findFirst().orElseThrow(() -> new IllegalArgumentException("the step is no longer in the history"));
		return context(run, rows, steps.parse(runs.triggerBody(run.eventId())), row, node(run.graph(), nodeId));
	}

	private StepContext context(RunStore.Run run, List<Done> rows, Object event, Done row, Graph.Node node) {
		@SuppressWarnings("unchecked")
		var config = (Map<String, Object>) node.config().get("undo");
		if (config.get("connection") != null) {
			var name = String.valueOf(config.get("connection"));
			var now = jdbc.sql("select id from connection where name = ? and owner_id = ?").params(name, user.id()).query(Long.class).optional();
			if (now.isEmpty() || !now.get().equals(row.connection())) {
				throw new IllegalArgumentException("the connection " + name + " this step used is gone; one made"
						+ " again under that name may be for another account");
			}
		}
		var data = new HashMap<String, Object>();
		data.put("trigger", Map.of("body", event));
		data.put("steps", outputs(run.graph(), rows, row.item()));
		data.put("output", read(row.output()));
		if (row.item() >= 0) {
			data.put("loop", loop(run.graph(), rows, row));
		}
		Function<String, Object> lookup = root -> root.equals("secret") ? steps.secrets() : data.get(root);
		return new StepContext(run.workflow(), run.id(), row.node(), new byte[0], config, lookup);
	}

	/** By node ID, what steps gave: those outside any loop, and those of the same loop item. */
	private Map<String, Object> outputs(Graph graph, List<Done> rows, int item) {
		var outputs = new LinkedHashMap<String, Object>();
		for (var row : rows) {
			if (row.item() == -1 || row.item() == item) {
				if (row.status().equals("succeeded")) {
					outputs.put(row.node(), read(row.output()));
				}
				else if (row.handled()) {
					outputs.put(row.node(), Map.of("error", String.valueOf(row.error())));
				}
			}
		}
		return outputs;
	}

	private Map<String, Object> loop(Graph graph, List<Done> rows, Done row) {
		var loop = graph.nodes().stream()
				.filter(node -> node.type().equals("loop") && Graph.loopBody(node.id(), graph.edges()).contains(row.node()))
				.findFirst().orElseThrow();
		var output = rows.stream().filter(found -> found.node().equals(loop.id())).findFirst().orElseThrow().output();
		var data = new LinkedHashMap<String, Object>();
		data.put("item", ((List<?>) ((Map<?, ?>) read(output)).get("items")).get(row.item()));
		data.put("index", row.item());
		return data;
	}

	private Object read(String output) {
		return output == null ? null : json.readValue(output, Object.class);
	}

	private List<Done> rows(long runId) {
		return jdbc.sql("""
				select node_id, item, type, status, handled, output::text as output, error, undo_connection
				from run_step where run_id = ?
				order by finished_at desc nulls first, done_order desc""")
				.param(runId)
				.query((row, n) -> new Done(row.getString("node_id"), row.getInt("item"), row.getString("type"),
						row.getString("status"), row.getBoolean("handled"), row.getString("output"),
						row.getString("error"), row.getObject("undo_connection", Long.class)))
				.list();
	}

	private static Graph.Node node(Graph graph, String id) {
		return graph.nodes().stream().filter(node -> node.id().equals(id)).findFirst().orElseThrow();
	}

	private static Item cant(Done row, String why) {
		return new Item(row.node(), row.item(), "cant", null, null, null, why);
	}
}
