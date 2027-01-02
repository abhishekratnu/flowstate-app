package com.example.flowstate.engine;

import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Validator;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Carries out one step, for a run or for a test in the editor. Saves nothing. */
@Component
public class StepRunner {

	private static final int MAX_ERROR_LENGTH = 2000;

	private final Map<String, Step> steps;
	private final Map<String, Object> secrets;
	private final JsonMapper json;

	StepRunner(List<Step> steps, Environment environment, JsonMapper json) {
		this.steps = steps.stream().collect(Collectors.toMap(Step::type, Function.identity()));
		this.secrets = secretsIn(environment);
		this.json = json;
	}

	/**
	 * @param event the trigger's body, as {@link #parse} gave it
	 * @param outputs by node ID, what the steps before this one gave
	 */
	public StepResult run(Graph.Node node, String workflow, long runId, byte[] body, Object event,
			Map<String, Object> outputs) throws Exception {
		return run(node, workflow, runId, body, event, outputs, null, Map.of());
	}

	/** @param loop the item and index being worked on, or null outside a loop */
	public StepResult run(Graph.Node node, String workflow, long runId, byte[] body, Object event,
			Map<String, Object> outputs, Map<String, Object> loop, Map<String, Object> inputs) throws Exception {
		return run(node, workflow, runId, body, event, null, outputs, loop, inputs);
	}

	/** @param kind what kind of event it was, read as {@code trigger.event}, or null */
	public StepResult run(Graph.Node node, String workflow, long runId, byte[] body, Object event, String kind,
			Map<String, Object> outputs, Map<String, Object> loop, Map<String, Object> inputs) throws Exception {
		var step = steps.get(node.type());
		if (step == null) {
			throw new IllegalStateException("unknown step type " + node.type());
		}
		var data = new HashMap<String, Object>();
		data.put("trigger", kind == null ? Map.of("body", event) : Map.of("body", event, "event", kind));
		data.put("steps", outputs);
		if (loop != null) {
			data.put("loop", loop);
		}
		return step.run(new StepContext(workflow, runId, node.id(), body, node.config(),
				root -> root.equals("secret") && step.allowsSecrets() ? secrets : data.get(root), inputs));
	}

	public boolean actsOutside(String type) {
		var step = steps.get(type);
		return step != null && step.actsOutside();
	}

	/** What {@code {{secret.NAME}}} reads. */
	public Map<String, Object> secrets() {
		return secrets;
	}

	/** The body as data if it is JSON, otherwise as text. */
	public Object parse(byte[] body) {
		try {
			var value = json.readValue(body, Object.class);
			return value == null ? "" : value;
		}
		catch (JacksonException e) {
			return new String(body, StandardCharsets.UTF_8);
		}
	}

	/** What to show the owner about a failure. */
	public static String describe(Exception e) {
		var message = e.getMessage() == null ? e.toString() : e.getMessage();
		// Postgres text cannot hold a NUL
		var text = message.replace("\0", "");
		return text.length() > MAX_ERROR_LENGTH ? text.substring(0, MAX_ERROR_LENGTH) : text;
	}

	/** Looks up {@code secret.NAME} only in variables set aside for it. */
	private static Map<String, Object> secretsIn(Environment environment) {
		return new AbstractMap<>() {
			@Override
			public boolean containsKey(Object name) {
				return get(name) != null;
			}

			@Override
			public Object get(Object name) {
				return environment.getProperty(Validator.SECRET_PREFIX + name);
			}

			@Override
			public Set<Entry<String, Object>> entrySet() {
				return Set.of();
			}
		};
	}
}
