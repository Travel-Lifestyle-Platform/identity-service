package dev.lifestyle.identity;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The owner's view of who has access and until when; every call checks that the caller is the owner. */
@RestController
@RequestMapping("/people")
class PeopleController {

	record PersonView(UUID identityId, String displayName, String status, OffsetDateTime accessUntil, boolean owner) {
	}

	private final PlatformIdentities identities;
	private final AccessLifecycle access;
	private final AuthentikUsers authentik;

	PeopleController(PlatformIdentities identities, AccessLifecycle access, AuthentikUsers authentik) {
		this.identities = identities;
		this.access = access;
		this.authentik = authentik;
	}

	@GetMapping
	List<PersonView> people(@AuthenticationPrincipal Jwt jwt) {
		requireOwner(jwt);
		// No `subject`: the Authentik id stays inside this service.
		return identities.people().stream().map(p -> new PersonView(p.identityId(), p.displayName(), p.status(), p.accessUntil(), p.owner())).toList();
	}

	@PostMapping("/{id}/extend")
	PersonView extend(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		requireOwner(jwt);
		access.extend(id);
		return identities.person(id).map(p -> new PersonView(p.identityId(), p.displayName(), p.status(), p.accessUntil(), p.owner())).orElseThrow();
	}

	@PostMapping("/{id}/block")
	ResponseEntity<Void> block(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		requireOwner(jwt);
		access.block(id);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/{id}/unblock")
	ResponseEntity<Void> unblock(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		requireOwner(jwt);
		access.unblock(id);
		return ResponseEntity.noContent().build();
	}

	@DeleteMapping("/{id}")
	ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
		requireOwner(jwt);
		access.delete(id);
		return ResponseEntity.noContent().build();
	}

	@ExceptionHandler(AccessLifecycle.UnknownPerson.class)
	@ResponseStatus(HttpStatus.NOT_FOUND)
	void unknown() {
	}

	@ExceptionHandler(AccessLifecycle.EndPassed.class)
	@ResponseStatus(HttpStatus.CONFLICT)
	void endPassed() {
	}

	private void requireOwner(Jwt jwt) {
		if (!MeController.identity(identities, authentik, jwt).owner()) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN);
		}
	}

}
