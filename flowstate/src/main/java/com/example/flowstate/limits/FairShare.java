package com.example.flowstate.limits;

import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Keeps one account from holding every worker. Counted in memory, as there is one server. */
@Component
public class FairShare {

	private final Limits limits;
	private final int atOnce;
	private final Map<Long, Integer> running = new HashMap<>();

	FairShare(Limits limits, @Value("${flowstate.limits.runs-at-once}") int atOnce) {
		this.limits = limits;
		this.atOnce = atOnce;
	}

	/** @return false if this account already has its share; otherwise {@link #finish} must follow */
	public boolean start(long userId) {
		var unlimited = limits.unlimited(userId);
		synchronized (running) {
			var now = running.getOrDefault(userId, 0);
			if (!unlimited && now >= atOnce) {
				return false;
			}
			running.put(userId, now + 1);
			return true;
		}
	}

	public void finish(long userId) {
		synchronized (running) {
			running.computeIfPresent(userId, (id, now) -> now > 1 ? now - 1 : null);
		}
	}
}
