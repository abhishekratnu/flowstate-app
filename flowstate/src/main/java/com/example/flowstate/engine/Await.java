package com.example.flowstate.engine;

import java.time.Duration;

/** What a step asks the run to wait for: an event at {@code address} whose {@code field} is {@code value}. */
public record Await(String address, String secretEnv, String field, String value, Duration timeout) {
}
