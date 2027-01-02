package com.example.flowstate.api;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.flowstate.limits.Limits;
import com.example.flowstate.secret.UserSecrets;
import com.example.flowstate.user.CurrentUser;
import com.example.flowstate.connection.Connections;
import com.example.flowstate.connector.AppEvents;
import com.example.flowstate.installation.InstallationStore;
import com.example.flowstate.connector.Connector;
import com.example.flowstate.engine.Step;
import com.example.flowstate.engine.StepInfo;
import com.example.flowstate.engine.Await;
import com.example.flowstate.engine.StepRunner;
import com.example.flowstate.waiting.Waits;
import com.example.flowstate.webhook.EventIntake;
import com.example.flowstate.webhook.Samples;
import com.example.flowstate.workflow.Graph;
import com.example.flowstate.workflow.Validator;
import com.example.flowstate.workflow.Workflow;
import com.example.flowstate.workflow.WorkflowDraft;
import com.example.flowstate.workflow.WorkflowService;

import tools.jackson.databind.json.JsonMapper;

/** What the visual editor needs beyond loading and saving. */
@RestController
@RequestMapping("/api")
class EditorController {

	private final Waits waits;
	private final InstallationStore installations;

	record StepType(String type, boolean allowsSecrets, StepInfo info) {
	}

	/**
	 * @param webhookSecrets by connector, names of the environment variables meant for signing its webhooks
	 * @param secrets names usable as {@code secret.NAME}
	 * @param connections their names
	 */
	record Catalog(List<StepType> steps, Map<String, List<String>> webhookSecrets, List<String> secrets,
			List<String> connections, List<AppTrigger> appTriggers) {
	}

	/** An app whose events can start a workflow. @param accounts the ones this user has connected */
	record AppTrigger(String app, String label, List<AppEvents.EventType> events, List<String> accounts) {
	}

	/** @param body null if there is no sample yet */
	record SampleView(String body, Instant receivedAt, Instant listeningUntil, String event) {
	}

	/**
	 * @param node the ID of the step to run
	 * @param body the sample event
	 * @param outputs by node ID, the results of earlier tests
	 */
	record TestStep(String name, String connector, String secretEnv, List<Graph.Node> nodes, List<Graph.Edge> edges,
			String node, String body, Map<String, Object> outputs, String waitSample, String event) {
	}

	/** @param error null if the step succeeded */
	record TestResult(Object output, boolean stops, String waitFor, String port, String error) {
	}

	private static final int MAX_BODY_BYTES = 1024 * 1024;
	private static final Pattern VARIABLE = Pattern.compile("[A-Z][A-Z0-9_]*");
	private static final String WEBHOOK_SECRET_SUFFIX = "_WEBHOOK_SECRET";

	private final UserSecrets userSecrets;
	private final CurrentUser user;
	private final Limits limits;
	private final List<Step> steps;
	private final List<Connector> connectors;
	private final ConfigurableEnvironment environment;
	private final WorkflowService workflows;
	private final Validator validator;
	private final Samples samples;
	private final StepRunner runner;
	private final EventIntake intake;
	private final Connections accounts;
	private final JsonMapper json;
	private final Clock clock;

	EditorController(List<Step> steps, List<Connector> connectors, ConfigurableEnvironment environment,
			WorkflowService workflows, Validator validator, Samples samples, StepRunner runner, EventIntake intake,
			Connections accounts, JsonMapper json, Clock clock, Waits waits, InstallationStore installations,
			UserSecrets userSecrets, CurrentUser user, Limits limits) {
		this.userSecrets = userSecrets;
		this.user = user;
		this.limits = limits;
		this.installations = installations;
		this.waits = waits;
		this.accounts = accounts;
		this.json = json;
		this.clock = clock;
		this.steps = steps;
		this.connectors = connectors;
		this.environment = environment;
		this.workflows = workflows;
		this.validator = validator;
		this.samples = samples;
		this.runner = runner;
		this.intake = intake;
	}

	/** Names only: the value of a secret never leaves the server. Only the owner is shown server variables. */
	@GetMapping("/catalog")
	Catalog catalog() {
		var variables = new TreeSet<String>();
		var owner = limits.isOwner(user.id());
		for (var source : environment.getPropertySources()) {
			if (owner && source instanceof EnumerablePropertySource<?> listed) {
				for (var name : listed.getPropertyNames()) {
					if (VARIABLE.matcher(name).matches() && hasValue(name)) {
						variables.add(name);
					}
				}
			}
		}
		var saved = userSecrets.names();
		variables.addAll(saved.stream().filter(name -> name.endsWith(WEBHOOK_SECRET_SUFFIX)).toList());
		var webhookSecrets = new TreeMap<String, List<String>>();
		for (var connector : connectors) {
			webhookSecrets.put(connector.id(), variables.stream()
					.filter(name -> name.endsWith(WEBHOOK_SECRET_SUFFIX) && canSign(connector, name))
					.toList());
		}
		var secrets = new TreeSet<>(saved);
		variables.stream()
				.filter(name -> name.startsWith(Validator.SECRET_PREFIX))
				.map(name -> name.substring(Validator.SECRET_PREFIX.length()))
				.forEach(secrets::add);
		var types = steps.stream()
				.map(step -> new StepType(step.type(), step.allowsSecrets(), step.info()))
				.toList();
		return new Catalog(types, webhookSecrets, List.copyOf(secrets),
				accounts.all().stream().map(Connections.View::name).toList(), appTriggers());
	}

	private List<AppTrigger> appTriggers() {
		var connected = installations.all();
		return connectors.stream()
				.filter(connector -> connector.appEvents().isPresent())
				.map(connector -> new AppTrigger(connector.id(), connector.label(),
						connector.appEvents().get().events(),
						connected.stream().filter(found -> found.app().equals(connector.id()))
								.map(InstallationStore.Row::account).toList()))
				.toList();
	}

	private boolean canSign(Connector connector, String variable) {
		try {
			connector.webhookVerifier().requireValidSecret(userSecrets.signing(variable).orElse(null));
			return true;
		}
		catch (IllegalArgumentException e) {
			return false;
		}
	}

	private boolean hasValue(String variable) {
		var value = environment.getProperty(variable);
		return value != null && !value.isBlank();
	}

	@GetMapping("/workflows/{id}/sample")
	SampleView sample(@PathVariable long id) {
		workflows.get(id);
		return samples.find(id)
				.map(found -> new SampleView(
						found.body() == null ? null : new String(found.body(), StandardCharsets.UTF_8),
						found.receivedAt(), found.listeningUntil(), found.event()))
				.orElse(new SampleView(null, null, null, null));
	}

	@PutMapping(path = "/workflows/{id}/sample", consumes = "text/plain")
	SampleView saveSample(@PathVariable long id, @RequestParam(required = false) String event,
			@RequestBody(required = false) byte[] body) {
		workflows.get(id);
		samples.save(id, checked(body == null ? new byte[0] : body), event);
		return sample(id);
	}

	@PostMapping("/workflows/{id}/listen")
	SampleView listen(@PathVariable long id) {
		workflows.get(id);
		samples.listen(id);
		return sample(id);
	}

	@DeleteMapping("/workflows/{id}/listen")
	SampleView stopListening(@PathVariable long id) {
		workflows.get(id);
		samples.stopListening(id);
		return sample(id);
	}

	/** Really does what the step does, on the draft as it is in the editor. Saves nothing. */
	@PostMapping(path = "/test-step", consumes = "application/json")
	TestResult testStep(@RequestBody String request) {
		var test = ApiErrors.STRICT.readValue(request, TestStep.class);
		var draft = new WorkflowDraft(test.name(), test.connector(), test.secretEnv(), test.nodes(), test.edges());
		var node = draft.nodes().stream()
				.filter(found -> found != null && found.id() != null && found.id().equals(test.node()))
				.findFirst()
				.orElseThrow(() -> new IllegalArgumentException("no such step " + test.node()));
		var errors = validator.check(draft).stream()
				.filter(problem -> node.id().equals(problem.node()))
				.map(problem -> new WorkflowService.Error(test.name(), problem.node(), problem.message()))
				.toList();
		if (!errors.isEmpty()) {
			throw new WorkflowService.Invalid(errors);
		}
		var body = checked((test.body() == null ? "" : test.body()).getBytes(StandardCharsets.UTF_8));
		var outputs = test.outputs() == null ? Map.<String, Object>of() : test.outputs();
		var inputs = new LinkedHashMap<String, Object>();
		draft.edges().stream().filter(edge -> node.id().equals(edge.to()) && outputs.containsKey(edge.from()))
				.forEach(edge -> inputs.put(edge.from(), outputs.get(edge.from())));
		var loop = firstItem(node.id(), draft, outputs);
		try {
			var result = runner.run(node, String.valueOf(test.name()), 0, body, runner.parse(body), test.event(),
					outputs, loop, inputs);
			if (result.await() != null) {
				return tried(result.await(), test.waitSample());
			}
			return new TestResult(result.output(), result.stops(),
					result.waitFor() == null ? null : result.waitFor().toString(), result.port(), null);
		}
		catch (Exception e) {
			return new TestResult(null, false, null, null, StepRunner.describe(e));
		}
	}

	/**
	 * A wait is not waited out. This says what it would wait for, and tries that on a sample: the one typed,
	 * or else the last event that reached the address.
	 */
	private TestResult tried(Await await, String typed) {
		var sample = typed != null && !typed.isBlank()
				? Optional.of(checked(typed.getBytes(StandardCharsets.UTF_8)))
				: waits.latest(await.address());
		var output = new LinkedHashMap<String, Object>();
		output.put("match", await.field());
		output.put("value", await.value());
		output.put("found", sample.isPresent());
		sample.ifPresent(found -> {
			output.put("matches", waits.matches(found, await.field(), await.value()));
			output.put("body", runner.parse(found));
		});
		return new TestResult(output, false, null, null, null);
	}

	/** A step inside a loop is tried on the first item, as the loop's own test gave it. */
	private static Map<String, Object> firstItem(String node, WorkflowDraft draft, Map<String, Object> outputs) {
		return draft.nodes().stream()
				.filter(loop -> loop != null && "loop".equals(loop.type())
						&& Graph.loopBody(loop.id(), draft.edges()).contains(node))
				.findFirst()
				.map(loop -> {
					if (outputs.get(loop.id()) instanceof Map<?, ?> output && output.get("items") instanceof List<?> items
							&& !items.isEmpty()) {
						var data = new LinkedHashMap<String, Object>();
						data.put("item", items.getFirst());
						data.put("index", 0);
						return (Map<String, Object>) data;
					}
					return null;
				})
				.orElse(null);
	}

	/** Runs the saved workflow on the sample, whether or not it is switched on. */
	@PostMapping("/workflows/{id}/test-run")
	@ResponseStatus(HttpStatus.CREATED)
	Map<String, Long> testRun(@PathVariable long id) {
		var workflow = workflows.getRunnable(id);
		// only a webhook has events to take a sample of: the others say when they ran
		if (!workflow.trigger().receivesEvents()) {
			return start(workflow, "test-run.", fired(workflow), null);
		}
		var sample = samples.find(id);
		return start(workflow, "test-run.", sample.map(Samples.Sample::body).orElse(new byte[0]),
				sample.map(Samples.Sample::event).orElse(null));
	}

	/** For a workflow that is not waiting on anyone else: start it, switched on or not. */
	@PostMapping("/workflows/{id}/run")
	@ResponseStatus(HttpStatus.CREATED)
	Map<String, Long> runNow(@PathVariable long id) {
		var workflow = workflows.getRunnable(id);
		if (workflow.trigger().receivesEvents()) {
			throw new IllegalArgumentException("a webhook workflow is started by its events; use a test run");
		}
		return start(workflow, "manual.", fired(workflow), null);
	}

	private byte[] fired(Workflow workflow) {
		return json.writeValueAsBytes(workflow.trigger().event(clock.instant()));
	}

	private Map<String, Long> start(Workflow workflow, String prefix, byte[] body, String event) {
		var runId = intake.accept(workflow, prefix + UUID.randomUUID(), body, event).orElseThrow();
		return Map.of("runId", runId);
	}

	private static byte[] checked(byte[] body) {
		if (body.length > MAX_BODY_BYTES) {
			throw new IllegalArgumentException("the sample is larger than 1 MB");
		}
		return body;
	}
}
