package com.example.flowstate.connection;

/**
 * What a request needs to be let in.
 *
 * @param value the whole header, holding {@code secret}
 * @param secret what must not be kept anywhere
 */
public record Access(String header, String value, String secret) {

	/** So that it cannot end up in a log by accident. */
	@Override
	public String toString() {
		return "Access[" + header + "]";
	}
}
