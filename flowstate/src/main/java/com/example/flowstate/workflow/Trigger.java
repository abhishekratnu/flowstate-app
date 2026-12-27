package com.example.flowstate.workflow;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.scheduling.support.CronExpression;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What starts a workflow: an event sent to its hook, a schedule, or only the owner.
 *
 * @param cron for a schedule: minute, hour, day of month, month and day of week
 * @param timeZone the zone {@code cron} is read in, such as {@code Europe/London}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Trigger(String type, String cron, String timeZone) {

	private static final String WEBHOOK_TYPE = "webhook";
	private static final String SCHEDULE_TYPE = "schedule";
	private static final String MANUAL_TYPE = "manual";

	public static final Trigger WEBHOOK = new Trigger(WEBHOOK_TYPE, null, null);
	public static final Trigger MANUAL = new Trigger(MANUAL_TYPE, null, null);

	public Trigger {
		type = type == null ? WEBHOOK_TYPE : type;
	}

	public static Trigger schedule(String cron, String timeZone) {
		return new Trigger(SCHEDULE_TYPE, cron, timeZone);
	}

	boolean isKnown() {
		return type.equals(WEBHOOK_TYPE) || type.equals(SCHEDULE_TYPE) || type.equals(MANUAL_TYPE);
	}

	public boolean isWebhook() {
		return type.equals(WEBHOOK_TYPE);
	}

	public boolean isSchedule() {
		return type.equals(SCHEDULE_TYPE);
	}

	/** @throws IllegalArgumentException saying why a schedule cannot be followed */
	void check() {
		if (next(Instant.now()).isEmpty()) {
			throw new IllegalArgumentException("the schedule never comes: check the day and month");
		}
	}

	/**
	 * The first time the schedule comes after the one given.
	 *
	 * @throws IllegalArgumentException if the schedule is not well formed
	 */
	public Optional<Instant> next(Instant after) {
		var next = expression().next(ZonedDateTime.ofInstant(after, zone()));
		return Optional.ofNullable(next).map(ZonedDateTime::toInstant);
	}

	/** What the steps of a run see as the event, when no one sent one. */
	public Map<String, Object> event(Instant firedAt) {
		var zone = isSchedule() ? zone() : ZoneId.of("UTC");
		var at = ZonedDateTime.ofInstant(firedAt.truncatedTo(ChronoUnit.SECONDS), zone);
		var event = new LinkedHashMap<String, Object>();
		event.put("firedAt", at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
		event.put("date", at.toLocalDate().toString());
		event.put("weekday", at.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH));
		event.put("timeZone", zone.getId());
		return event;
	}

	private CronExpression expression() {
		var fields = cron == null ? new String[0] : cron.strip().split("\\s+");
		if (fields.length != 5) {
			throw new IllegalArgumentException(
					"a schedule needs five fields: minute, hour, day of month, month, day of week");
		}
		try {
			// Spring's has seconds in front
			return CronExpression.parse("0 " + String.join(" ", fields));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("the schedule is not valid: " + e.getMessage());
		}
	}

	private ZoneId zone() {
		if (timeZone == null || !ZoneId.getAvailableZoneIds().contains(timeZone)) {
			throw new IllegalArgumentException("unknown time zone " + timeZone);
		}
		return ZoneId.of(timeZone);
	}
}
