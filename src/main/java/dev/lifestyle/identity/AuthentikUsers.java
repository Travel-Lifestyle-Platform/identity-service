package dev.lifestyle.identity;

import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** Blocks, unblocks and deletes people in Authentik, so sign-in stops for every app at once (ADR-016). */
@Component
class AuthentikUsers {

	private static final Logger log = LoggerFactory.getLogger(AuthentikUsers.class);

	private final RestClient http;

	// Token of the `identity-service` service account: view/change/delete users only (blueprint in platform-infrastructure).
	AuthentikUsers(@Value("${authentik.url}") String url, @Value("${authentik.token}") String token) {
		// Buffered = Content-Length instead of chunked: Authentik ignores a chunked PATCH body and still answers 200.
		this.http = RestClient.builder().baseUrl(url).defaultHeader("Authorization", "Bearer " + token).bufferContent((uri, method) -> true).build();
	}

	void setActive(String subject, boolean active) {
		pk(subject).ifPresent(pk -> http.patch().uri("/api/v3/core/users/{pk}/", pk).body(Map.of("is_active", active)).retrieve().toBodilessEntity());
	}

	void delete(String subject) {
		pk(subject).ifPresent(pk -> http.delete().uri("/api/v3/core/users/{pk}/", pk).retrieve().toBodilessEntity());
	}

	/** The person still exists in Authentik and may sign in: a token alone must not create an identity (TC-L11). */
	boolean isActive(String subject) {
		return user(subject).map(u -> u.path("is_active").asBoolean(false)).orElse(false);
	}

	private Optional<Long> pk(String subject) {
		Optional<Long> pk = user(subject).map(u -> u.path("pk").asLong());
		if (pk.isEmpty()) {
			log.warn("No Authentik user for identity subject; nothing to change");
		}
		return pk;
	}

	// The OIDC provider issues the user's UUID as `sub` (sub_mode user_uuid), which the API can filter on.
	private Optional<JsonNode> user(String subject) {
		if (subject == null) {
			return Optional.empty();
		}
		JsonNode results = http.get().uri("/api/v3/core/users/?uuid={uuid}", subject).retrieve().body(JsonNode.class).path("results");
		return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
	}

}
