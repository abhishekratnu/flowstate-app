package com.example.flowstate.workflow;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Ready-made workflows with blanks, written {@code [[name]]}, to fill in. Each is a file in
 * {@code resources/templates}; the number in front of its name sets the order.
 */
@Component
public class Templates {

	/**
	 * @param kind "text", or "timezone" for one the browser can suggest
	 * @param initial what the form starts with
	 */
	public record Blank(String name, String label, String kind, String initial, String help) {
	}

	/**
	 * @param trigger the kind of trigger the workflow will have
	 * @param connector whose events it is written for, or null for any
	 */
	public record Template(String id, String name, String description, String trigger, String connector,
			List<Blank> blanks) {
	}

	private record Loaded(Template template, Map<?, ?> workflow) {
	}

	private static final Pattern FILE = Pattern.compile("\\d+-(.+)\\.yaml");
	private static final Pattern BLANK = Pattern.compile("\\[\\[([A-Za-z]+)]]");
	private static final int MAX_VALUE = 2000;

	private final Map<String, Loaded> templates = new LinkedHashMap<>();

	Templates() {
		try {
			var files = new PathMatchingResourcePatternResolver().getResources("classpath:templates/*.yaml");
			// by the number, so that 10 comes after 9
			Arrays.sort(files, Comparator.comparingInt(Templates::number));
			for (var file : files) {
				var loaded = load(file);
				templates.put(loaded.template().id(), loaded);
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("cannot read the templates", e);
		}
	}

	public List<Template> all() {
		return templates.values().stream().map(Loaded::template).toList();
	}

	/**
	 * The template with its blanks filled in. The values go into the workflow after the file has been
	 * read, so nothing in them can change its shape.
	 *
	 * @return empty if there is no such template
	 * @throws IllegalArgumentException if the values are not exactly those asked for
	 */
	public Optional<WorkflowDraft> draft(String id, String name, String connector, String secretEnv,
			Map<String, String> values) {
		var loaded = templates.get(id);
		if (loaded == null) {
			return Optional.empty();
		}
		var given = values == null ? Map.<String, String>of() : values;
		for (var blank : loaded.template().blanks()) {
			var value = given.get(blank.name());
			if (value == null || value.isBlank() || value.length() > MAX_VALUE) {
				throw new IllegalArgumentException(
						"fill in '" + blank.label() + "', with at most " + MAX_VALUE + " characters");
			}
		}
		if (given.size() != loaded.template().blanks().size()) {
			throw new IllegalArgumentException("this template has no such blank");
		}
		var tree = com.example.flowstate.expression.Template.mapStrings(loaded.workflow(),
				text -> BLANK.matcher(text).replaceAll(found -> java.util.regex.Matcher
						.quoteReplacement(given.get(found.group(1)).strip())),
				key -> key);
		var draft = WorkflowFile.entry((Map<?, ?>) tree).toDraft();
		return Optional.of(new WorkflowDraft(name, connector, secretEnv, draft.nodes(), draft.edges(), null,
				draft.trigger()));
	}

	private static int number(Resource file) {
		return Integer.parseInt(file.getFilename().split("-", 2)[0]);
	}

	@SuppressWarnings("unchecked")
	private static Loaded load(Resource file) throws IOException {
		var matcher = FILE.matcher(file.getFilename());
		if (!matcher.matches()) {
			throw new IllegalStateException("a template file is named 1-some-name.yaml, not " + file.getFilename());
		}
		Map<String, Object> tree;
		try (var reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8)) {
			tree = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
		}
		var blanks = ((List<Map<String, String>>) tree.get("blanks")).stream()
				.map(blank -> new Blank(blank.get("name"), blank.get("label"), blank.getOrDefault("kind", "text"),
						blank.getOrDefault("initial", ""), blank.getOrDefault("help", "")))
				.toList();
		var workflow = (Map<String, Object>) tree.get("workflow");
		var trigger = workflow.get("trigger") instanceof Map<?, ?> written ? String.valueOf(written.get("type"))
				: Trigger.WEBHOOK.type();
		return new Loaded(new Template(matcher.group(1), (String) tree.get("name"), (String) tree.get("description"),
				trigger, (String) tree.get("connector"), blanks), workflow);
	}
}
