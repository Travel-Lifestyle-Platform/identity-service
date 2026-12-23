package dev.lifestyle.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class AccessPolicyTest {

	static final Instant END = Instant.parse("2027-06-23T12:00:00Z");

	static Instant daysBefore(double days) {
		return END.minus(Duration.ofMinutes((long) (days * 24 * 60)));
	}

	@Test
	void remindsOnceAtEachThresholdAndNeverInBetween() {
		assertThat(AccessPolicy.reminderDue(END, null, daysBefore(40))).isEmpty();
		assertThat(AccessPolicy.reminderDue(END, null, daysBefore(29.5))).hasValue(30);
		assertThat(AccessPolicy.reminderDue(END, 30, daysBefore(20))).isEmpty();
		assertThat(AccessPolicy.reminderDue(END, 30, daysBefore(13.9))).hasValue(14);
		assertThat(AccessPolicy.reminderDue(END, 14, daysBefore(0.5))).hasValue(1);
	}

	@Test
	void aMissedRunSendsOnlyTheLatestReminder() {
		// Cluster was off for two weeks: one reminder for 3 days left, not a burst of 30/14/7/3.
		assertThat(AccessPolicy.reminderDue(END, null, daysBefore(2.5))).hasValue(3);
	}

	@Test
	void graceRemindsDailyThenBlocks() {
		assertThat(AccessPolicy.reminderDue(END, 0, END.plus(Duration.ofHours(30)))).hasValue(-1);
		assertThat(AccessPolicy.blockDue(END, END.plus(Duration.ofDays(6)))).isFalse();
		assertThat(AccessPolicy.blockDue(END, END.plus(Duration.ofDays(7)).plusSeconds(1))).isTrue();
	}

	@Test
	void extendsSixMonthsFromTheLaterOfTodayAndTheEnd() {
		assertThat(AccessPolicy.extended(END, daysBefore(10))).isEqualTo(Instant.parse("2027-12-23T12:00:00Z"));
		Instant late = END.plus(Duration.ofDays(20));
		assertThat(AccessPolicy.extended(END, late)).isEqualTo(Instant.parse("2028-01-13T12:00:00Z"));
	}

}
