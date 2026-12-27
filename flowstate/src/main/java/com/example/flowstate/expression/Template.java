package com.example.flowstate.expression;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import tools.jackson.databind.json.JsonMapper;

/**
 * Text with {@code {{...}}} expressions. An expression reads data by path, writes a literal or calls
 * one of the fixed functions below; nothing else can be run. Data is never parsed as an expression.
 */
public final class Template {

	/** Turns a value read from a path into the text put into the result. */
	public interface Encoder {
		String encode(List<String> path, String text);
	}

	private sealed interface Node {
	}

	private record Text(String text) implements Node {
	}

	private record Literal(Object value) implements Node {
	}

	private record Path(List<String> parts) implements Node {
	}

	private record Call(String name, List<Node> arguments) implements Node {
	}

	/** A path that leads nowhere, told apart from one that leads to null. */
	private static final class Missing extends IllegalArgumentException {
		Missing(List<String> path) {
			super("there is nothing at " + String.join(".", path));
		}
	}

	private static final Map<String, Integer> ARGUMENTS = Map.ofEntries(Map.entry("upper", 1), Map.entry("lower", 1),
			Map.entry("trim", 1), Map.entry("length", 1), Map.entry("json", 1), Map.entry("not", 1),
			Map.entry("exists", 1), Map.entry("default", 2), Map.entry("join", 2), Map.entry("equals", 2),
			Map.entry("greaterThan", 2), Map.entry("lessThan", 2), Map.entry("contains", 2), Map.entry("and", 2),
			Map.entry("or", 2), Map.entry("lines", 2));

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final List<Node> nodes;

	private Template(List<Node> nodes) {
		this.nodes = nodes;
	}

	/** @throws IllegalArgumentException if an expression is not well formed */
	public static Template parse(String source) {
		var parser = new Parser(source);
		return new Template(parser.template());
	}

	/** Every path read, in the order written. */
	public List<List<String>> paths() {
		var found = new ArrayList<List<String>>();
		nodes.forEach(node -> collect(node, found));
		return found;
	}

	private static void collect(Node node, List<List<String>> into) {
		if (node instanceof Path path) {
			into.add(path.parts());
		}
		else if (node instanceof Call call) {
			call.arguments().forEach(argument -> collect(argument, into));
		}
	}

	/**
	 * @param data looks up the first part of a path, or returns null
	 * @return the value itself if the template is a single expression, otherwise text
	 */
	public Object render(Function<String, Object> data) {
		if (nodes.size() == 1 && !(nodes.getFirst() instanceof Text)) {
			return evaluate(nodes.getFirst(), data);
		}
		return renderText(data, (path, text) -> text);
	}

	/** Always text. The encoder sees each value that goes into it. */
	public String renderText(Function<String, Object> data, Encoder encoder) {
		var out = new StringBuilder();
		for (var node : nodes) {
			if (node instanceof Text text) {
				out.append(text.text());
			}
			else {
				var path = node instanceof Path read ? read.parts() : List.<String>of();
				out.append(encoder.encode(path, asText(evaluate(node, data))));
			}
		}
		return out.toString();
	}

	/** Renders every string inside maps and lists. */
	public static Object renderTree(Object tree, Function<String, Object> data) {
		return mapStrings(tree, text -> parse(text).render(data), UnaryOperator.identity());
	}

	/** Rebuilds maps and lists, replacing each string value and each key. */
	public static Object mapStrings(Object tree, Function<String, Object> value, UnaryOperator<String> key) {
		return switch (tree) {
			case String text -> value.apply(text);
			case Map<?, ?> map -> {
				var copy = new java.util.LinkedHashMap<String, Object>();
				map.forEach((name, item) -> copy.put(key.apply(String.valueOf(name)), mapStrings(item, value, key)));
				yield copy;
			}
			case List<?> list -> list.stream().map(item -> mapStrings(item, value, key)).toList();
			case null, default -> tree;
		};
	}

	public static String asText(Object value) {
		return switch (value) {
			case null -> "";
			case Map<?, ?> map -> JSON.writeValueAsString(map);
			case Collection<?> list -> JSON.writeValueAsString(list);
			default -> value.toString();
		};
	}

	private static Object evaluate(Node node, Function<String, Object> data) {
		return switch (node) {
			case Text text -> text.text();
			case Literal literal -> literal.value();
			case Path path -> read(path.parts(), data);
			case Call call -> call(call.name(), call.arguments(), data);
		};
	}

	private static Object read(List<String> path, Function<String, Object> data) {
		Object value = data.apply(path.getFirst());
		if (value == null) {
			throw new Missing(path);
		}
		return follow(path, path.subList(1, path.size()), value);
	}

	private static Object follow(List<String> path, List<String> parts, Object value) {
		for (var part : parts) {
			if (value instanceof Map<?, ?> map && map.containsKey(part)) {
				value = map.get(part);
			}
			else if (value instanceof List<?> list && part.matches("\\d{1,9}") && Integer.parseInt(part) < list.size()) {
				value = list.get(Integer.parseInt(part));
			}
			else {
				throw new Missing(path);
			}
		}
		return value;
	}

	private static Object call(String name, List<Node> arguments, Function<String, Object> data) {
		// these two are about whether the first argument is there at all
		if (name.equals("exists") || name.equals("default")) {
			Object value = null;
			var there = true;
			try {
				value = evaluate(arguments.getFirst(), data);
			}
			catch (Missing e) {
				there = false;
			}
			if (name.equals("exists")) {
				return there && value != null;
			}
			return value != null ? value : evaluate(arguments.get(1), data);
		}
		var a = evaluate(arguments.getFirst(), data);
		return switch (name) {
			case "upper" -> asText(a).toUpperCase(java.util.Locale.ROOT);
			case "lower" -> asText(a).toLowerCase(java.util.Locale.ROOT);
			case "trim" -> asText(a).strip();
			case "json" -> JSON.writeValueAsString(a);
			case "not" -> !truth(a);
			case "length" -> a instanceof Collection<?> list ? list.size()
					: a instanceof Map<?, ?> map ? map.size() : asText(a).length();
			case "and" -> truth(a) && truth(evaluate(arguments.get(1), data));
			case "or" -> truth(a) || truth(evaluate(arguments.get(1), data));
			default -> {
				var b = evaluate(arguments.get(1), data);
				yield switch (name) {
					case "equals" -> same(a, b);
					case "greaterThan" -> number(a).compareTo(number(b)) > 0;
					case "lessThan" -> number(a).compareTo(number(b)) < 0;
					case "contains" -> a instanceof Collection<?> list
							? list.stream().anyMatch(item -> same(item, b)) : asText(a).contains(asText(b));
					case "lines" -> {
						if (!(a instanceof Collection<?> list)) {
							throw new IllegalArgumentException("lines needs a list");
						}
						var path = List.of(asText(b).split("\\."));
						yield list.stream()
								.map(item -> asText(follow(path, path, item)))
								.collect(Collectors.joining("\n"));
					}
					case "join" -> {
						if (!(a instanceof Collection<?> list)) {
							throw new IllegalArgumentException("join needs a list");
						}
						yield list.stream().map(Template::asText).collect(Collectors.joining(asText(b)));
					}
					default -> throw new IllegalStateException("no such function " + name);
				};
			}
		};
	}

	private static boolean same(Object a, Object b) {
		if (a instanceof Number && b instanceof Number) {
			return number(a).compareTo(number(b)) == 0;
		}
		return Objects.equals(a, b);
	}

	private static boolean truth(Object value) {
		if (value instanceof Boolean truth) {
			return truth;
		}
		throw new IllegalArgumentException("expected true or false");
	}

	// the message leaves the value out: it may be private
	private static BigDecimal number(Object value) {
		try {
			return new BigDecimal(String.valueOf(value));
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("expected a number");
		}
	}

	private static final class Parser {

		private static final int MAX_DEPTH = 20;

		private final String source;
		private int at;

		Parser(String source) {
			this.source = source;
		}

		List<Node> template() {
			var nodes = new ArrayList<Node>();
			while (at < source.length()) {
				var open = source.indexOf("{{", at);
				if (open < 0) {
					nodes.add(new Text(source.substring(at)));
					break;
				}
				if (open > at) {
					nodes.add(new Text(source.substring(at, open)));
				}
				at = open + 2;
				nodes.add(expression(0));
				expect("}}");
			}
			return nodes;
		}

		private Node expression(int depth) {
			require(depth < MAX_DEPTH, "nested too deeply");
			skipSpaces();
			require(at < source.length(), "unfinished expression");
			var next = source.charAt(at);
			if (next == '\'' || next == '"') {
				return new Literal(quoted());
			}
			var word = word();
			require(!word.isEmpty(), "expected a value");
			if (word.matches("-?\\d+(\\.\\d+)?")) {
				return new Literal(new BigDecimal(word));
			}
			// "1.5" is read as one word, but a path is split at its dots
			var parts = new ArrayList<>(List.of(word.split("\\.", -1)));
			require(parts.stream().noneMatch(String::isEmpty), "misplaced '.'");
			skipSpaces();
			if (take("(")) {
				var arguments = new ArrayList<Node>();
				skipSpaces();
				if (!take(")")) {
					do {
						arguments.add(expression(depth + 1));
						skipSpaces();
					}
					while (take(","));
					expect(")");
				}
				var expected = ARGUMENTS.get(word);
				require(expected != null, "no such function " + word);
				require(arguments.size() == expected, word + " takes " + expected + " argument(s)");
				return new Call(word, arguments);
			}
			switch (word) {
				case "true", "false" -> {
					return new Literal(Boolean.valueOf(word));
				}
				case "null" -> {
					return new Literal(null);
				}
				default -> {
				}
			}
			while (take("[")) {
				skipSpaces();
				parts.add(at < source.length() && (source.charAt(at) == '\'' || source.charAt(at) == '"')
						? quoted() : word());
				skipSpaces();
				expect("]");
				if (take(".")) {
					var rest = word().split("\\.", -1);
					for (var part : rest) {
						require(!part.isEmpty(), "misplaced '.'");
						parts.add(part);
					}
				}
			}
			return new Path(List.copyOf(parts));
		}

		private String quoted() {
			var quote = source.charAt(at);
			var end = source.indexOf(quote, at + 1);
			require(end >= 0, "unfinished text in quotes");
			var text = source.substring(at + 1, end);
			at = end + 1;
			return text;
		}

		private String word() {
			var start = at;
			while (at < source.length()) {
				var c = source.charAt(at);
				if (!Character.isLetterOrDigit(c) && c != '_' && c != '-' && c != '.') {
					break;
				}
				at++;
			}
			return source.substring(start, at);
		}

		private void skipSpaces() {
			while (at < source.length() && Character.isWhitespace(source.charAt(at))) {
				at++;
			}
		}

		private boolean take(String token) {
			if (source.startsWith(token, at)) {
				at += token.length();
				return true;
			}
			return false;
		}

		private void expect(String token) {
			skipSpaces();
			require(take(token), "expected " + token);
		}

		private void require(boolean condition, String message) {
			if (!condition) {
				throw new IllegalArgumentException("bad expression: " + message);
			}
		}
	}
}
