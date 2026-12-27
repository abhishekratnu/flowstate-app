package com.example.flowstate.engine;

import java.util.List;

/**
 * How the editor presents a kind of step.
 *
 * @param fields the settings it has a form for
 * @param freeForm whether the settings are any names and values, rather than {@code fields}
 * @param ports exits the step always has, besides the ordinary and "error" ones
 * @param casesField the setting that names further exits, or null
 * @param plainExit whether arrows can leave without naming an exit
 */
public record StepInfo(String label, String description, List<Field> fields, boolean freeForm, List<String> ports,
		String casesField, boolean plainExit) {

	public StepInfo(String label, String description, List<Field> fields, boolean freeForm) {
		this(label, description, fields, freeForm, List.of(), null, true);
	}

	public enum Kind {
		/** One line. */
		TEXT,
		/** Several lines. */
		LONG_TEXT,
		/** One of {@link Field#options()}. */
		CHOICE,
		/** Names and values. */
		PAIRS,
		/** Text, or data written as JSON. */
		VALUE,
		/** A list of texts. */
		LIST,
		/** The name of one of the owner's connections. */
		CONNECTION,
		/** Where events are sent. Made by the server, so only shown. */
		ADDRESS,
		/** The variable holding a webhook's signing secret. */
		WEBHOOK_SECRET,
		/** A request that reverses what the step did: method, URL, connection, headers and body. */
		UNDO
	}

	public record Field(String name, String label, Kind kind, boolean required, String help, String placeholder,
			List<String> options) {

		public static Field of(String name, String label, Kind kind, boolean required, String help,
				String placeholder) {
			return new Field(name, label, kind, required, help, placeholder, List.of());
		}
	}
}
