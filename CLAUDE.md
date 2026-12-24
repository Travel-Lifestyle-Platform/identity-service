# CLAUDE.md

Purpose: Platform Identity — the durable, product-blind `identityId` of every Subject, linked to its Authentik subject (ADR-012, ADR-016).

Classification: Service/API (`REP-CLS-01`).

Canonical commands: `./gradlew bootRun`, `./gradlew test`, `./gradlew build`; `docker build -t identity-service .`. Tests need Docker (Testcontainers).

Governed by: `000_ENGINEERING_PLAYBOOK.md`, `020_REPOSITORY_STANDARD.md`; platform decisions in `engineering-ecosystem/docs/adr/` (ADR-012, ADR-013, ADR-016) and `docs/domains/platform-identity/domain.md` there.

Constraints and hazards:

- Public repository — never commit secrets, internal hostnames, IPs or home-lab versions.
- Product-blind: no Food/Finance/Travel data, no authorization decisions, no relationships between Subjects (ADR-012).
- Invariant 14 is enforced by the `authentication_method` primary key — never replace it with an application-level check.
- Every request carries an Authentik JWT that this service validates itself, even behind `api-gateway`. A valid token is not enough: `/me` refuses blocked people and creates identities only for active Authentik users (TC-L11); food-service relies on that.
- Access lifecycle: only the owner (`is_owner`) may list, extend, block or delete people; the owner row is never changed by those calls. Never log Telegram request URLs (the bot token is in the path) — go through `TelegramOwnerBot.call`.
- No email storage or lookup yet (deferred to sharing in food-service); never list users (ADR-016).
