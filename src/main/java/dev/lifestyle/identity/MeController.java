package dev.lifestyle.identity;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MeController {

	// Authentik's `sub` is the same for every OIDC client of one install, so the provider is the install, not the issuer URL.
	static final String PROVIDER = "authentik";

	private final PlatformIdentities identities;

	MeController(PlatformIdentities identities) {
		this.identities = identities;
	}

	@GetMapping("/me")
	PlatformIdentities.PlatformIdentity me(@AuthenticationPrincipal Jwt jwt) {
		return identity(identities, jwt);
	}

	static PlatformIdentities.PlatformIdentity identity(PlatformIdentities identities, Jwt jwt) {
		String name = jwt.hasClaim("name") ? jwt.getClaimAsString("name") : jwt.getClaimAsString("preferred_username");
		return identities.resolve(PROVIDER, jwt.getSubject(), name);
	}

}
