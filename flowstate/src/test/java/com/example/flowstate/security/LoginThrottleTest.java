package com.example.flowstate.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class LoginThrottleTest {

	private final MovingClock clock = new MovingClock();
	private final LoginThrottle throttle = new LoginThrottle(clock, 3, Duration.ofMinutes(15));

	@Test
	void anAddressGetsAFewTriesAndThenWaits() {
		for (int i = 0; i < 3; i++) {
			assertThat(throttle.tryAttempt("203.0.113.1")).isTrue();
		}

		assertThat(throttle.tryAttempt("203.0.113.1")).isFalse();
		assertThat(throttle.tryAttempt("203.0.113.2")).isTrue();
	}

	@Test
	void tryingWhileBlockedDoesNotMakeTheWaitLonger() {
		for (int i = 0; i < 4; i++) {
			throttle.tryAttempt("a");
		}
		clock.forward(Duration.ofMinutes(14));
		assertThat(throttle.tryAttempt("a")).isFalse();

		clock.forward(Duration.ofMinutes(2));

		assertThat(throttle.tryAttempt("a")).isTrue();
	}

	@Test
	void oldFailuresAreForgotten() {
		throttle.tryAttempt("a");
		throttle.tryAttempt("a");
		clock.forward(Duration.ofMinutes(16));

		for (int i = 0; i < 3; i++) {
			assertThat(throttle.tryAttempt("a")).isTrue();
		}
	}

	@Test
	void signingInClearsTheCount() {
		throttle.tryAttempt("a");
		throttle.tryAttempt("a");
		throttle.succeeded("a");

		for (int i = 0; i < 3; i++) {
			assertThat(throttle.tryAttempt("a")).isTrue();
		}
	}

	/** One customer usually holds a whole /64, and could otherwise use a new address every time. */
	@Test
	void addressesOfOneIpv6NetworkCountTogether() {
		for (int i = 1; i <= 3; i++) {
			assertThat(throttle.tryAttempt("2001:db8:1:2::" + i)).isTrue();
		}

		assertThat(throttle.tryAttempt("2001:db8:1:2:ffff:ffff:ffff:ffff")).isFalse();
		assertThat(throttle.tryAttempt("2001:db8:1:3::1")).isTrue();
	}

	private static class MovingClock extends Clock {
		private Instant now = Instant.parse("2026-01-01T00:00:00Z");

		void forward(Duration by) {
			now = now.plus(by);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}
}
