package com.example.flowstate.workflow;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The YAML form of workflows. Read directly, not through Spring's binder: step settings are free-form
 * and their keys must stay exactly as written.
 */
public final class WorkflowFile {

	/**
	 * @param hookId null to have one made up
	 * @param enabled null if the file does not say
	 * @param edges null for a straight line through the steps
	 */
	public record Entry(String name, @JsonProperty("hook-id") String hookId, String connector,
			@JsonProperty("secret-env") String secretEnv, Boolean enabled, List<Workflow.Step> steps,
			List<Graph.Edge> edges, @JsonProperty("on-failure") String onFailure, TriggerEntry trigger) {

		public WorkflowDraft toDraft() {
			var nodes = new ArrayList<Graph.Node>();
			var line = new ArrayList<Graph.Edge>();
			for (var step : steps == null ? List.<Workflow.Step>of() : steps) {
				var id = step == null || step.id() == null ? "step" + (nodes.size() + 1) : step.id();
				if (!nodes.isEmpty()) {
					line.add(new Graph.Edge(nodes.getLast().id(), id));
				}
				nodes.add(step == null ? new Graph.Node(id, null)
						: new Graph.Node(id, step.type(), step.with(), step.position()));
			}
			return new WorkflowDraft(name, connector, secretEnv, nodes, edges == null ? line : edges, null,
					trigger == null ? null : new Trigger(trigger.type(), trigger.cron(), trigger.timeZone(), trigger.events()));
		}
	}

	/** Left out for a webhook. */
	public record TriggerEntry(String type, String cron, @JsonProperty("time-zone") String timeZone,
			List<String> events) {
	}

	private record Root(List<Entry> workflows) {
	}

	private static final JsonMapper JSON = JsonMapper.builder()
			// a misspelled key is an error, not something to skip
			.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.build();

	private WorkflowFile() {
	}

	/** @throws IllegalArgumentException if this is not a workflow file */
	public static List<Entry> read(String yaml) {
		var options = new LoaderOptions();
		options.setAllowDuplicateKeys(false);
		Object tree;
		try {
			tree = new Yaml(new SafeConstructor(options)).load(yaml);
		}
		catch (org.yaml.snakeyaml.error.YAMLException e) {
			throw new IllegalArgumentException("not valid YAML: " + e.getMessage());
		}
		require(tree instanceof Map<?, ?> map && map.get("workflows") != null, "no workflows found");
		requireTextKeys(tree);
		List<Entry> workflows;
		try {
			workflows = JSON.convertValue(tree, Root.class).workflows();
		}
		catch (JacksonException e) {
			throw new IllegalArgumentException(e.getOriginalMessage());
		}
		require(!workflows.isEmpty(), "no workflows found");
		var names = new HashSet<String>();
		for (var workflow : workflows) {
			require(workflow != null && workflow.name() != null, "every workflow needs a name");
			require(names.add(workflow.name()), "workflow name used twice: " + workflow.name());
		}
		return workflows;
	}

	/** One workflow already read from YAML, for the templates. */
	static Entry entry(Map<?, ?> tree) {
		return JSON.convertValue(tree, Entry.class);
	}

	public static String write(List<Workflow> workflows) {
		return write(workflows, id -> null);
	}

	/** @param names gives the name of a workflow, as the file refers to it by that */
	public static String write(List<Workflow> workflows, LongFunction<String> names) {
		var options = new DumperOptions();
		options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
		options.setSplitLines(false);
		return new Yaml(options).dump(Map.of("workflows", workflows.stream().map(w -> toTree(w, names)).toList()));
	}

	private static Map<String, Object> toTree(Workflow workflow, LongFunction<String> names) {
		var tree = new LinkedHashMap<String, Object>();
		tree.put("name", workflow.name());
		tree.put("hook-id", workflow.hookId());
		var trigger = workflow.trigger();
		if (trigger.isWebhook()) {
			tree.put("connector", workflow.connector());
			tree.put("secret-env", workflow.secretEnv());
		}
		else {
			if (trigger.isApp()) {
				tree.put("connector", workflow.connector());
			}
			var written = new LinkedHashMap<String, Object>();
			written.put("type", trigger.type());
			if (trigger.cron() != null) {
				written.put("cron", trigger.cron());
			}
			if (trigger.timeZone() != null) {
				written.put("time-zone", trigger.timeZone());
			}
			if (trigger.events() != null) {
				written.put("events", trigger.events());
			}
			tree.put("trigger", written);
		}
		tree.put("enabled", workflow.enabled());
		var onFailure = workflow.onFailure() == null ? null : names.apply(workflow.onFailure());
		if (onFailure != null) {
			tree.put("on-failure", onFailure);
		}
		var nodes = workflow.graph().nodes();
		tree.put("steps", nodes.stream().map(node -> {
			var step = new LinkedHashMap<String, Object>();
			step.put("id", node.id());
			step.put("type", node.type());
			if (!node.config().isEmpty()) {
				step.put("with", new LinkedHashMap<>(node.config()));
			}
			if (node.position() != null) {
				step.put("position", pair("x", node.position().x(), "y", node.position().y()));
			}
			return step;
		}).toList());
		var line = Graph.line(nodes.stream().map(node -> new Workflow.Step(node.id(), node.type(), null)).toList());
		if (!line.edges().equals(workflow.graph().edges())) {
			tree.put("edges", workflow.graph().edges().stream()
					.map(edge -> {
						var written = pair("from", edge.from(), "to", edge.to());
						if (edge.port() != null) {
							written.put("port", edge.port());
						}
						return written;
					})
					.toList());
		}
		return tree;
	}

	// in the order given, unlike Map.of
	private static Map<String, Object> pair(String first, Object a, String second, Object b) {
		var pair = new LinkedHashMap<String, Object>();
		pair.put(first, a);
		pair.put(second, b);
		return pair;
	}

	private static void requireTextKeys(Object tree) {
		if (tree instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				// an unquoted {{...}} is read by YAML as a map inside a map
				require(!(key instanceof Map) && !(key instanceof List), "put quotes around values that start with {{");
				requireTextKeys(value);
			});
		}
		else if (tree instanceof List<?> list) {
			list.forEach(WorkflowFile::requireTextKeys);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
