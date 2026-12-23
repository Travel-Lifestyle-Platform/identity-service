package dev.lifestyle.identity;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.OptionalInt;

/** When to remind the owner, when to block, how far to extend. Pure, so the schedule is tested without a clock or a database. */
final class AccessPolicy {

	static final int MONTHS = 6;
	// Access keeps working this long past the end date while the owner is reminded daily (owner away on holiday).
	static final Duration GRACE = Duration.ofDays(7);
	// Days left at which the owner gets a reminder; negative = during the grace period.
	static final List<Integer> REMIND_AT_DAYS = List.of(30, 14, 7, 3, 1, 0, -1, -2, -3, -4, -5, -6);

	private AccessPolicy() {
	}

	/** Whole days left until the end date, rounded up (0 = ends today, negative = in grace). */
	static int daysLeft(Instant accessUntil, Instant now) {
		long seconds = Duration.between(now, accessUntil).toSeconds();
		return (int) Math.ceilDiv(seconds, 86_400);
	}

	/** The reminder to send now, if a threshold has been reached that was not reminded yet. */
	static OptionalInt reminderDue(Instant accessUntil, Integer remindedAtDays, Instant now) {
		int left = daysLeft(accessUntil, now);
		return REMIND_AT_DAYS.stream()
			.filter(t -> left <= t && (remindedAtDays == null || t < remindedAtDays))
			.mapToInt(Integer::intValue)
			.min();
	}

	static boolean blockDue(Instant accessUntil, Instant now) {
		return now.isAfter(accessUntil.plus(GRACE));
	}

	/** Six more months from the later of today and the current end date. */
	static Instant extended(Instant accessUntil, Instant now) {
		Instant from = accessUntil.isAfter(now) ? accessUntil : now;
		return OffsetDateTime.ofInstant(from, ZoneOffset.UTC).plusMonths(MONTHS).toInstant();
	}

}
