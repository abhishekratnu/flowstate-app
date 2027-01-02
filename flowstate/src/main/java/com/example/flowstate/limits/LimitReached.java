package com.example.flowstate.limits;

/** An account has had as much as it may. The message is for the user. */
public class LimitReached extends IllegalArgumentException {

	public LimitReached(String message) {
		super(message);
	}
}
