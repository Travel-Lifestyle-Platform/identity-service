package dev.lifestyle.identity;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class MeController {

	// Authentik's `sub` is the same for every OIDC client of one install, so the provider is the install, not the issuer URL.
	static final String PROVIDER = "authentik";

	private final PlatformIdentities identities;
	private final AuthentikUsers authentik;

	MeController(PlatformIdentities identities, AuthentikUsers authentik) {
		this.identities = identities;
		this.authentik = authentik;
	}

	@GetMapping("/me")
	PlatformIdentities.PlatformIdentity me(@AuthenticationPrincipal Jwt jwt) {
		return identity(identities, authentik, jwt);
	}

	/**
	 * The caller's identity, or 403: a blocked person is refused at once, although their access token stays valid up
	 * to an hour, and a deleted person's token cannot create a new identity (TC-L11).
	 */
	static PlatformIdentities.PlatformIdentity identity(PlatformIdentities identities, AuthentikUsers authentik, Jwt jwt) {
		String subject = jwt.getSubject();
		var identity = identities.find(PROVIDER, subject).orElseGet(() -> {
			if (!authentik.isActive(subject)) {
				throw new ResponseStatusException(HttpStatus.FORBIDDEN);
			}
			String name = jwt.hasClaim("name") ? jwt.getClaimAsString("name") : jwt.getClaimAsString("preferred_username");
			return identities.resolve(PROVIDER, subject, name);
		});
		if (!"ACTIVE".equals(identity.status())) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN);
		}
		return identity;
	}

}
