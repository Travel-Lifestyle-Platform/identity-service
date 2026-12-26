package dev.lifestyle.identity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PlatformIdentities {

	record PlatformIdentity(UUID identityId, String displayName, String status, OffsetDateTime accessUntil, boolean owner) {
	}

	/** A person as the owner and the access sweep see them; `subject` is the Authentik user UUID (ADR-016). */
	record Person(UUID identityId, String displayName, String status, OffsetDateTime accessUntil, boolean owner, Integer remindedAtDays, String subject) {
	}

	private static final String PERSON = """
			SELECT i.identity_id, i.display_name, i.status, i.access_until, i.is_owner AS owner, i.reminded_at_days, m.subject
			FROM platform_identity i LEFT JOIN authentication_method m ON m.identity_id = i.identity_id AND m.provider = 'authentik'
			""";

	private final JdbcClient db;
	private final TransactionTemplate tx;
	private final Outbox outbox;

	PlatformIdentities(JdbcClient db, TransactionTemplate tx, Outbox outbox) {
		this.outbox = outbox;
		this.db = db;
		this.tx = tx;
	}

	/** Returns the identity linked to this external subject, creating it on first sight (ADR-016: invite-only is Authentik's job). */
	PlatformIdentity resolve(String provider, String subject, String displayName) {
		return find(provider, subject).orElseGet(() -> {
			tx.executeWithoutResult(status -> {
				UUID id = db.sql("INSERT INTO platform_identity (display_name, access_until) VALUES (?, now() + make_interval(months => ?)) RETURNING identity_id")
					.params(displayName, AccessPolicy.MONTHS)
					.query(UUID.class)
					.single();
				int linked = db.sql("INSERT INTO authentication_method (provider, subject, identity_id) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
					.params(provider, subject, id)
					.update();
				// A concurrent first request linked this subject already: drop ours and use theirs.
				if (linked == 0) {
					status.setRollbackOnly();
				}
			});
			return find(provider, subject).orElseThrow();
		});
	}

	List<Person> people() {
		return db.sql(PERSON + "ORDER BY i.is_owner DESC, i.access_until").query(Person.class).list();
	}

	Optional<Person> person(UUID identityId) {
		return db.sql(PERSON + "WHERE i.identity_id = ?").param(identityId).query(Person.class).optional();
	}

	// The owner row is never changed or deleted through these: its end stays NULL (constraint owner_has_no_end).
	void extend(UUID identityId, OffsetDateTime until) {
		db.sql("UPDATE platform_identity SET access_until = ?, reminded_at_days = NULL, status = 'ACTIVE' WHERE identity_id = ? AND NOT is_owner")
			.params(until, identityId)
			.update();
	}

	void suspend(UUID identityId) {
		db.sql("UPDATE platform_identity SET status = 'SUSPENDED' WHERE identity_id = ? AND NOT is_owner").param(identityId).update();
	}

	void unblock(UUID identityId) {
		db.sql("UPDATE platform_identity SET status = 'ACTIVE' WHERE identity_id = ? AND NOT is_owner").param(identityId).update();
	}

	void reminded(UUID identityId, int daysLeft) {
		db.sql("UPDATE platform_identity SET reminded_at_days = ? WHERE identity_id = ?").params(daysLeft, identityId).update();
	}

	/**
	 * Deletes the person here and announces {@code identity.deleted} in the same transaction (ADR-023): every product
	 * service deletes its own data of that person when the event arrives.
	 */
	void delete(UUID identityId) {
		tx.executeWithoutResult(status -> {
			outbox.add("identity.deleted", 1, identityId, java.util.Map.of());
			db.sql("DELETE FROM authentication_method WHERE identity_id = ? AND identity_id IN (SELECT identity_id FROM platform_identity WHERE NOT is_owner)")
				.param(identityId)
				.update();
			db.sql("DELETE FROM platform_identity WHERE identity_id = ? AND NOT is_owner").param(identityId).update();
		});
	}

	Optional<PlatformIdentity> find(String provider, String subject) {
		return db.sql("""
				SELECT i.identity_id, i.display_name, i.status, i.access_until, i.is_owner AS owner
				FROM authentication_method m JOIN platform_identity i USING (identity_id)
				WHERE m.provider = ? AND m.subject = ?""")
			.params(provider, subject)
			.query(PlatformIdentity.class)
			.optional();
	}

}
