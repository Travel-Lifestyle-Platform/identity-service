package dev.lifestyle.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Real RS256 tokens against the real validator: issuer, audience and expiry are checked, not mocked. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MeEndpointTest {

	static final String ISSUER = "http://auth.test/application/o/platform-web/";
	static final String AUDIENCE = "platform-web";
	static final KeyPair KEYS = rsaKeys();
	// Authentik stand-in: every subject is an active user unless listed here.
	static final Set<String> INACTIVE = ConcurrentHashMap.newKeySet();
	static final Set<String> DELETED = ConcurrentHashMap.newKeySet();

	@DynamicPropertySource
	static void jwt(DynamicPropertyRegistry registry) throws Exception {
		// Same properties as the Deployment: keys fetched from a JWKS URL, issuer and audience checked.
		byte[] jwks = new JWKSet(new RSAKey.Builder((RSAPublicKey) KEYS.getPublic()).keyID("test").build()).toString().getBytes();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/jwks", exchange -> {
			exchange.sendResponseHeaders(200, jwks.length);
			exchange.getResponseBody().write(jwks);
			exchange.close();
		});
		server.createContext("/api/v3/core/users/", exchange -> {
			String uuid = exchange.getRequestURI().getQuery().substring("uuid=".length());
			byte[] body = (DELETED.contains(uuid) ? "{\"results\":[]}"
					: "{\"results\":[{\"pk\":1,\"is_active\":" + !INACTIVE.contains(uuid) + "}]}").getBytes();
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		registry.add("authentik.url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
		registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks");
		registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
		registry.add("spring.security.oauth2.resourceserver.jwt.audiences", () -> AUDIENCE);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient db;

	@Test
	void firstCallCreatesTheIdentityAndLaterCallsReturnTheSameOne() throws Exception {
		String token = token(ISSUER, AUDIENCE, uniqueSubject(), Instant.now().plusSeconds(60));
		String first = mvc.perform(get("/me").header("Authorization", "Bearer " + token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.displayName").value("Alex"))
			.andExpect(jsonPath("$.status").value("ACTIVE"))
			.andExpect(jsonPath("$.email").value("alex@example.com"))
			.andReturn().getResponse().getContentAsString();
		assertThat(db.sql("SELECT count(*) FROM information_schema.columns WHERE column_name = 'email'").query(Integer.class).single()).isZero();
		String second = mvc.perform(get("/me").header("Authorization", "Bearer " + token))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertThat((String) JsonPath.read(second, "$.identityId")).isEqualTo(JsonPath.read(first, "$.identityId"));
	}

	@Test
	void rejectsMissingWrongAndExpiredTokens() throws Exception {
		Instant later = Instant.now().plusSeconds(60);
		mvc.perform(get("/me")).andExpect(status().isUnauthorized());
		for (String bad : new String[] {
				token("http://evil.test/", AUDIENCE, uniqueSubject(), later),
				token(ISSUER, "another-client", uniqueSubject(), later),
				token(ISSUER, AUDIENCE, uniqueSubject(), Instant.now().minusSeconds(120)),
				idToken() }) {
			mvc.perform(get("/me").header("Authorization", "Bearer " + bad)).andExpect(status().isUnauthorized());
		}
	}

	@Test
	void newPeopleGetSixMonthsAndOnlyTheOwnerSeesEveryone() throws Exception {
		String person = token(ISSUER, AUDIENCE, uniqueSubject(), Instant.now().plusSeconds(60));
		mvc.perform(get("/me").header("Authorization", "Bearer " + person))
			.andExpect(jsonPath("$.owner").value(false))
			.andExpect(jsonPath("$.accessUntil").isNotEmpty());
		mvc.perform(get("/people").header("Authorization", "Bearer " + person)).andExpect(status().isForbidden());

		String owner = token(ISSUER, AUDIENCE, uniqueSubject(), Instant.now().plusSeconds(60));
		String id = JsonPath.read(mvc.perform(get("/me").header("Authorization", "Bearer " + owner)).andReturn().getResponse().getContentAsString(), "$.identityId");
		db.sql("UPDATE platform_identity SET is_owner = false, access_until = now() + interval '1 year' WHERE is_owner").update();
		db.sql("UPDATE platform_identity SET is_owner = true, access_until = NULL WHERE identity_id = ?::uuid").param(id).update();
		mvc.perform(get("/people").header("Authorization", "Bearer " + owner))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].owner").value(true))
			.andExpect(jsonPath("$[0].subject").doesNotExist());
	}

	@Test
	void aBlockedPersonIsRefusedAtOnceAlthoughTheTokenIsStillValid() throws Exception {
		String subject = uniqueSubject();
		String token = token(ISSUER, AUDIENCE, subject, Instant.now().plusSeconds(3600));
		String id = JsonPath.read(mvc.perform(get("/me").header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString(), "$.identityId");
		db.sql("UPDATE platform_identity SET status = 'SUSPENDED' WHERE identity_id = ?::uuid").param(id).update();
		mvc.perform(get("/me").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
		mvc.perform(get("/people").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
	}

	@Test
	void aTokenOfADeletedOrInactiveAuthentikUserCreatesNoIdentity() throws Exception {
		String deleted = uniqueSubject();
		String inactive = uniqueSubject();
		DELETED.add(deleted);
		INACTIVE.add(inactive);
		for (String subject : new String[] { deleted, inactive }) {
			mvc.perform(get("/me").header("Authorization", "Bearer " + token(ISSUER, AUDIENCE, subject, Instant.now().plusSeconds(60))))
				.andExpect(status().isForbidden());
			assertThat(db.sql("SELECT count(*) FROM authentication_method WHERE subject = ?").param(subject).query(Integer.class).single()).isZero();
		}
	}

	@Test
	void healthNeedsNoToken() throws Exception {
		mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
	}

	static String uniqueSubject() {
		return UUID.randomUUID().toString();
	}

	static String token(String issuer, String audience, String subject, Instant expires) throws Exception {
		return sign(claims(issuer, audience, subject, expires).claim("scope", "openid profile email").build());
	}

	/** Same issuer, audience and key as an access token, but no `scope` — what Authentik's ID token looks like. */
	static String idToken() throws Exception {
		return sign(claims(ISSUER, AUDIENCE, uniqueSubject(), Instant.now().plusSeconds(60)).build());
	}

	static JWTClaimsSet.Builder claims(String issuer, String audience, String subject, Instant expires) {
		return new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject)
			.claim("name", "Alex").claim("email", " Alex@Example.COM").issueTime(new Date()).expirationTime(Date.from(expires));
	}

	static String sign(JWTClaimsSet claims) throws Exception {
		var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
		jwt.sign(new RSASSASigner((RSAPrivateKey) KEYS.getPrivate()));
		return jwt.serialize();
	}

	static KeyPair rsaKeys() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

}
