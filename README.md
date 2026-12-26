# identity-service

## 1. Purpose and responsibility

Owns Platform Identity: one durable `identityId` per Subject, linked to the Subject's Authentik account. Created just-in-time on first sign-in (Authentik already admits only invited users). Product-blind — no product data, no authorization (ADR-012).

## 2. Repository classification

**Service/API** (`REP-CLS-01`).

## 3. Technology/runtime prerequisites

Java 25, Spring Boot 4.2, Gradle (wrapper included), PostgreSQL 18+ (`uuidv7()`). Docker for tests (Testcontainers) and the image.

## 4. Local setup

```
./gradlew build
```

## 5. How to run the primary workload

```
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/identity \
SPRING_DATASOURCE_USERNAME=identity SPRING_DATASOURCE_PASSWORD=... \
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=http://auth.localhost/application/o/platform-web/ \
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI=http://auth.localhost/application/o/platform-web/jwks/ \
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES=platform-web \
./gradlew bootRun   # http://localhost:8080
```

## 6. Canonical commands

| Command | Status |
|---|---|
| `setup` | `./gradlew build -x test` |
| `run` | `./gradlew bootRun` |
| `lint` | N/A — `javac` warnings only until a linter is chosen |
| `test` | `./gradlew test` (needs Docker) |
| `build` | `./gradlew bootJar` |
| `package` | `docker build -t identity-service .` |
| `validate` | `./gradlew build` |

## 7. Configuration contract

Environment only (Spring relaxed binding): `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`, `..._JWK_SET_URI`, `..._AUDIENCES`; `AUTHENTIK_URL` + `AUTHENTIK_TOKEN` (service account that may only view, change and delete users); optional `TELEGRAM_BOT_TOKEN` + `TELEGRAM_OWNER_CHAT_ID` (owner reminders; without them there are none, blocking still runs); `SPRING_RABBITMQ_*` (broker for the `identity.deleted` event, ADR-023). No secrets in the repository or the image; cluster values come from `platform-infrastructure`.

## 8. Main system boundaries and owned interfaces

| Endpoint | Auth | Answer |
|---|---|---|
| `GET /me` | Bearer JWT (Authentik) | `{identityId, displayName, status, accessUntil, owner, email}` (email from the token, passed on, never stored — for shared trip invitations); creates the identity on first call with 6 months of access, only if the Authentik user exists and is active; 403 for a blocked (`SUSPENDED`) person although their token is still valid (TC-L11) |
| `GET /people` | owner only | everyone with their end date (no Authentik ids) |
| `POST /people/{id}/extend` | owner only | 6 more months from the later of today and the end date; unblocks |
| `POST /people/{id}/block` | owner only | blocks sign-in in Authentik; data kept |
| `DELETE /people/{id}` | owner only | deletes the person in Authentik and here, and publishes `identity.deleted.v1` (exchange `identity`, through the outbox) so every product service deletes its data |
| `GET /actuator/health/{liveness,readiness}` | none | probes |

Reached only through `api-gateway` (`/api/identity/**`). Hourly access sweep: reminders to the owner in Telegram at 30/14/7/3/1 days before the end and daily during 7 days of grace, then the person is blocked in Authentik. The Telegram bot uses long polling (outbound only) and acts only on taps from the owner's chat. Owns the `identity` database (Flyway migrations in `src/main/resources/db/migration`).

## 9. Relevant architecture / ADR documentation

[ADR-012](https://github.com/Travel-Lifestyle-Platform/engineering-ecosystem/blob/main/docs/adr/ADR-012-platform-identity-domain-boundary.md) (boundary), [ADR-013](https://github.com/Travel-Lifestyle-Platform/engineering-ecosystem/blob/main/docs/adr/ADR-013-gateway-identity-authentication-clarification.md) (gateway vs identity), [ADR-016](https://github.com/Travel-Lifestyle-Platform/engineering-ecosystem/blob/main/docs/adr/ADR-016-authentik-authentication.md) (Authentik). Repository-local ADRs: [`docs/adr/`](docs/adr/).

## 10. Deployment or publication entry point

CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) tests, builds, scans (Trivy) and pushes `ghcr.io/travel-lifestyle-platform/identity-service:<sha>` on `main`. Clusters pull it via `platform-infrastructure` overlays.

## 11. Operational/runbook entry point

`platform-infrastructure/docs/runbooks/`. Readiness: `GET /actuator/health/readiness`.

## 12. Known repository-specific standards and deviations

There is exactly one owner (`is_owner`, no end date), set by hand once per environment:

```sql
-- after the owner has signed in once
UPDATE platform_identity SET is_owner = true, access_until = NULL WHERE display_name = '<owner name>';
```

Display name is copied from the token once, at creation; later changes in Authentik are not synced (`ChangeDisplayName` comes with the account page). This repository is public: no internal hostnames, IPs or secrets.
