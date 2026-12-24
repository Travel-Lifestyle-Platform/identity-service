package dev.lifestyle.identity;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Extend, block and delete people; hourly, remind the owner and block whoever's grace period is over. */
@Service
class AccessLifecycle {

	private static final Logger log = LoggerFactory.getLogger(AccessLifecycle.class);

	private final PlatformIdentities identities;
	private final AuthentikUsers authentik;
	private final ProductData products;
	private final ObjectProvider<OwnerNotifier> notifier;
	private final Clock clock;

	AccessLifecycle(PlatformIdentities identities, AuthentikUsers authentik, ProductData products, ObjectProvider<OwnerNotifier> notifier, Clock clock) {
		this.identities = identities;
		this.authentik = authentik;
		this.products = products;
		this.notifier = notifier;
		this.clock = clock;
	}

	/** Authentik first: if it fails, nothing changes here and the owner can simply try again. */
	OffsetDateTime extend(UUID identityId) {
		var person = identities.person(identityId).filter(p -> !p.owner()).orElseThrow(UnknownPerson::new);
		var until = AccessPolicy.extended(person.accessUntil().toInstant(), clock.instant()).atOffset(ZoneOffset.UTC);
		authentik.setActive(person.subject(), true);
		identities.extend(identityId, until);
		return until;
	}

	void block(UUID identityId) {
		var person = identities.person(identityId).filter(p -> !p.owner()).orElseThrow(UnknownPerson::new);
		authentik.setActive(person.subject(), false);
		identities.suspend(identityId);
	}

	/** Only while the end is still ahead; after it, the sweep would block again, so the owner extends instead. */
	void unblock(UUID identityId) {
		var person = identities.person(identityId).filter(p -> !p.owner()).orElseThrow(UnknownPerson::new);
		if (!person.accessUntil().toInstant().isAfter(clock.instant())) {
			throw new EndPassed();
		}
		authentik.setActive(person.subject(), true);
		identities.unblock(identityId);
	}

	/** Identity last: if a product service fails, the person is still listed and the owner simply deletes again. */
	void delete(UUID identityId) {
		var person = identities.person(identityId).filter(p -> !p.owner()).orElseThrow(UnknownPerson::new);
		authentik.delete(person.subject());
		products.delete(identityId);
		identities.delete(identityId);
	}

	@Scheduled(fixedDelayString = "${access.sweep-every:PT1H}", initialDelayString = "${access.sweep-after:PT1M}")
	void sweep() {
		var now = clock.instant();
		for (var person : identities.people()) {
			if (person.owner() || !"ACTIVE".equals(person.status())) {
				continue;
			}
			try {
				var until = person.accessUntil().toInstant();
				if (AccessPolicy.blockDue(until, now)) {
					block(person.identityId());
					notifier.ifAvailable(n -> n.blocked(person));
				}
				else {
					// Only remember a reminder that was actually sent, so turning Telegram on later still reminds.
					var n = notifier.getIfAvailable();
					var due = AccessPolicy.reminderDue(until, person.remindedAtDays(), now);
					if (n != null && due.isPresent()) {
						n.remind(person, due.getAsInt());
						identities.reminded(person.identityId(), due.getAsInt());
					}
				}
			}
			catch (RuntimeException e) {
				// One failing person must not stop the sweep for the others; the next run retries.
				log.error("Access sweep failed for {}", person.identityId(), e);
			}
		}
	}

	static class UnknownPerson extends RuntimeException {

	}

	static class EndPassed extends RuntimeException {

	}

	/** Where reminders go (Telegram today); absent = no reminders, blocking still happens. */
	interface OwnerNotifier {

		void remind(PlatformIdentities.Person person, int daysLeft);

		void blocked(PlatformIdentities.Person person);

	}

}
