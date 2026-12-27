package com.example.flowstate.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;

class TriggerTest {

	@Test
	void nextTimeIsInTheSchedulesTimeZone() {
		var daily = Trigger.schedule("0 9 * * *", "Asia/Kolkata");

		assertThat(daily.next(Instant.parse("2026-12-27T00:00:00Z"))).contains(Instant.parse("2026-12-27T03:30:00Z"));
		assertThat(daily.next(Instant.parse("2026-12-27T03:30:00Z"))).contains(Instant.parse("2026-12-28T03:30:00Z"));
	}

	@Test
	void keepsTheWallClockTimeWhenTheClocksChange() {
		var daily = Trigger.schedule("0 9 * * *", "Europe/London");

		assertThat(daily.next(Instant.parse("2027-03-27T12:00:00Z"))).contains(Instant.parse("2027-03-28T08:00:00Z"));
	}

	@Test
	void takesFiveFields() {
		assertThat(Trigger.schedule("*/5 * * * MON-FRI", "UTC").next(Instant.parse("2026-12-27T00:00:00Z")))
				.contains(Instant.parse("2026-12-28T00:00:00Z"));
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("0 0 9 * * *", "UTC").check())
				.withMessageContaining("five");
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("@daily", "UTC").check());
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("61 * * * *", "UTC").check());
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule(null, "UTC").check());
	}

	@Test
	void refusesAnUnknownTimeZoneOrATimeThatNeverComes() {
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("0 9 * * *", "Mars/Olympus").check())
				.withMessageContaining("time zone");
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("0 9 * * *", null).check());
		assertThatIllegalArgumentException().isThrownBy(() -> Trigger.schedule("0 0 31 2 *", "UTC").check())
				.withMessageContaining("never");
	}

	@Test
	void saysWhenItFired() {
		var event = Trigger.schedule("0 9 * * *", "Asia/Kolkata").event(Instant.parse("2026-12-27T03:30:00Z"));

		assertThat(event).isEqualTo(Map.of("firedAt", "2026-12-27T09:00:00+05:30", "date", "2026-12-27",
				"weekday", "Sunday", "timeZone", "Asia/Kolkata"));
		assertThat(Trigger.MANUAL.event(Instant.parse("2026-12-27T03:30:05.123Z")))
				.containsEntry("firedAt", "2026-12-27T03:30:05Z").containsEntry("timeZone", "UTC");
	}
}
