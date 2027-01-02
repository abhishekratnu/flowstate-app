package com.example.flowstate.workflow;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.scheduling.support.CronExpression;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What starts a workflow: an event sent to its hook, an event from an installed app, a schedule, or only
 * the owner.
 *
 * @param cron for a schedule: minute, hour, day of month, month and day of week
 * @param events for an app: the kinds of event that start it; none for all of them
 * @param timeZone the zone {@code cron} is read in, such as {@code Europe/London}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Trigger(String type, String cron, String timeZone, List<String> events) {

	private static final String WEBHOOK_TYPE = "webhook";
	private static final String SCHEDULE_TYPE = "schedule";
	private static final String MANUAL_TYPE = "manual";

	private static final String APP_TYPE = "app";

	public static final Trigger WEBHOOK = new Trigger(WEBHOOK_TYPE, null, null);
	public static final Trigger MANUAL = new Trigger(MANUAL_TYPE, null, null);

	public Trigger {
		type = type == null ? WEBHOOK_TYPE : type;
		events = events == null || events.isEmpty() ? null : List.copyOf(events);
	}

	public Trigger(String type, String cron, String timeZone) {
		this(type, cron, timeZone, null);
	}

	@JsonIgnore
	public boolean isApp() {
		return type.equals(APP_TYPE);
	}

	/** Whether someone else's event starts it, so that there is one to take a sample of. */
	public boolean receivesEvents() {
		return isWebhook() || isApp();
	}

	public boolean wants(String event) {
		return events == null || events.contains(event);
	}

	public static Trigger schedule(String cron, String timeZone) {
		return new Trigger(SCHEDULE_TYPE, cron, timeZone);
	}

	boolean isKnown() {
		return type.equals(WEBHOOK_TYPE) || type.equals(SCHEDULE_TYPE) || type.equals(MANUAL_TYPE) || type.equals(APP_TYPE);
	}

	@JsonIgnore
	public boolean isWebhook() {
		return type.equals(WEBHOOK_TYPE);
	}

	@JsonIgnore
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
