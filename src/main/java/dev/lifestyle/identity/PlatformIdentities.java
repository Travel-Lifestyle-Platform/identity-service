package dev.lifestyle.identity;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PlatformIdentities {

	record PlatformIdentity(UUID identityId, String displayName, String status) {
	}

	private final JdbcClient db;
	private final TransactionTemplate tx;

	PlatformIdentities(JdbcClient db, TransactionTemplate tx) {
		this.db = db;
		this.tx = tx;
	}

	/** Returns the identity linked to this external subject, creating it on first sight (ADR-016: invite-only is Authentik's job). */
	PlatformIdentity resolve(String provider, String subject, String displayName) {
		return find(provider, subject).orElseGet(() -> {
			tx.executeWithoutResult(status -> {
				UUID id = db.sql("INSERT INTO platform_identity (display_name) VALUES (?) RETURNING identity_id")
					.param(displayName)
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

	private Optional<PlatformIdentity> find(String provider, String subject) {
		return db.sql("""
				SELECT i.identity_id, i.display_name, i.status
				FROM authentication_method m JOIN platform_identity i USING (identity_id)
				WHERE m.provider = ? AND m.subject = ?""")
			.params(provider, subject)
			.query(PlatformIdentity.class)
			.optional();
	}

}
