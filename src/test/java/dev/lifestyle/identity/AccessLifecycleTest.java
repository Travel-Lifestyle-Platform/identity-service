package dev.lifestyle.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The sweep and the owner's Telegram buttons against a real database, with stand-ins for Authentik and Telegram that record every call. */
@SpringBootTest(properties = { "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://unused.test/jwks", "identity.outbox-delay=PT0.2S" })
@Import({ TestcontainersConfiguration.class, AccessLifecycleTest.TestClock.class })
class AccessLifecycleTest {

	static final long OWNER_CHAT = 1000;
	static final List<String> CALLS = new CopyOnWriteArrayList<>();
	static final ObjectMapper JSON = new ObjectMapper();

	@DynamicPropertySource
	static void fakes(DynamicPropertyRegistry registry) throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", AccessLifecycleTest::fake);
		server.start();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		registry.add("authentik.url", () -> base);
		registry.add("telegram.api-url", () -> base);
		registry.add("telegram.bot-token", () -> "TEST");
		registry.add("telegram.owner-chat-id", () -> OWNER_CHAT);
	}

	static void fake(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().toString();
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		String answer = "{\"ok\":true,\"result\":[]}";
		if (path.startsWith("/api/v3/core/users/?uuid=")) {
			answer = "{\"results\":[{\"pk\":42}]}";
		}
		else if (!path.endsWith("/getUpdates")) {
			CALLS.add(exchange.getRequestMethod() + " " + path + " " + body);
		}
		byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	@TestConfiguration
	static class TestClock {

		static Instant now = Instant.parse("2027-01-01T09:00:00Z");

		@Bean
		@Primary
		Clock testClock() {
			return new Clock() {
				@Override
				public ZoneOffset getZone() {
					return ZoneOffset.UTC;
				}

				@Override
				public Clock withZone(java.time.ZoneId zone) {
					return this;
				}

				@Override
				public Instant instant() {
					return now;
				}
			};
		}

	}

	@Autowired
	AccessLifecycle access;

	@Autowired
	RabbitTemplate rabbit;

	@Autowired
	PlatformIdentities identities;

	@Autowired
	TelegramOwnerBot bot;

	@Autowired
	JdbcClient db;

	@BeforeEach
	void reset() {
		TestClock.now = Instant.parse("2027-01-01T09:00:00Z");
		CALLS.clear();
	}

	@Test
	void remindsTheOwnerOnceThenBlocksAfterTheGracePeriod() {
		UUID mom = person("Mom", TestClock.now.plus(Duration.ofHours(60)));

		access.sweep();
		access.sweep();
		assertThat(calls("sendMessage", mom)).hasSize(1).first().asString().contains("Mom", "in 3 days", "x:" + mom, "b:" + mom, "d:" + mom);

		TestClock.now = TestClock.now.plus(Duration.ofDays(11));
		access.sweep();
		assertThat(status(mom)).isEqualTo("SUSPENDED");
		assertThat(CALLS).anyMatch(c -> c.startsWith("PATCH /api/v3/core/users/42/") && c.contains("\"is_active\":false"));
		assertThat(calls("sendMessage", mom)).last().asString().contains("now blocked", "data is kept");
	}

	@Test
	void theOwnerIsNeverRemindedOrBlocked() {
		UUID owner = person("Owner", TestClock.now.plus(Duration.ofDays(1)));
		db.sql("UPDATE platform_identity SET is_owner = false, access_until = now() + interval '1 year' WHERE is_owner").update();
		db.sql("UPDATE platform_identity SET is_owner = true, access_until = NULL WHERE identity_id = ?").param(owner).update();

		TestClock.now = TestClock.now.plus(Duration.ofDays(400));
		access.sweep();
		assertThat(calls("sendMessage", owner)).isEmpty();
		assertThat(status(owner)).isEqualTo("ACTIVE");
	}

	@Test
	void tapsFromAnyoneButTheOwnerAreIgnored() {
		UUID mom = person("Mom", TestClock.now.plus(Duration.ofDays(5)));
		bot.handle(tap(999, "b:" + mom));
		assertThat(status(mom)).isEqualTo("ACTIVE");
		assertThat(CALLS).anyMatch(c -> c.contains("answerCallbackQuery") && c.contains("Not allowed"));
	}

	@Test
	void extendUnblocksAndAddsSixMonths() {
		UUID mom = person("Mom", TestClock.now.minus(Duration.ofDays(10)));
		access.block(mom);

		bot.handle(tap(OWNER_CHAT, "x:" + mom));
		var after = identities.person(mom).orElseThrow();
		assertThat(after.status()).isEqualTo("ACTIVE");
		assertThat(after.accessUntil().toInstant()).isEqualTo(OffsetDateTime.ofInstant(TestClock.now, ZoneOffset.UTC).plusMonths(6).toInstant());
		assertThat(after.remindedAtDays()).isNull();
		assertThat(CALLS).anyMatch(c -> c.startsWith("PATCH /api/v3/core/users/42/") && c.contains("\"is_active\":true"));
	}

	@Test
	void unblockKeepsTheEndWhileItIsAhead() {
		UUID mom = person("Mom", TestClock.now.plus(Duration.ofDays(20)));
		access.block(mom);
		var end = identities.person(mom).orElseThrow().accessUntil();

		access.unblock(mom);
		var after = identities.person(mom).orElseThrow();
		assertThat(after.status()).isEqualTo("ACTIVE");
		assertThat(after.accessUntil()).isEqualTo(end);
		assertThat(CALLS).last().asString().startsWith("PATCH /api/v3/core/users/42/").contains("\"is_active\":true");
	}

	@Test
	void unblockAfterTheEndIsRefused() {
		UUID mom = person("Mom", TestClock.now.minus(Duration.ofDays(1)));
		access.block(mom);

		assertThatThrownBy(() -> access.unblock(mom)).isInstanceOf(AccessLifecycle.EndPassed.class);
		assertThat(status(mom)).isEqualTo("SUSPENDED");
	}

	@Test
	void deleteAsksFirstThenRemovesThePersonAndTheirData() {
		UUID mom = person("Mom", TestClock.now.plus(Duration.ofDays(5)));

		bot.handle(tap(OWNER_CHAT, "d:" + mom));
		assertThat(identities.person(mom)).isPresent();
		assertThat(CALLS).anyMatch(c -> c.contains("editMessageText") && c.contains("D:" + mom));

		bot.handle(tap(OWNER_CHAT, "D:" + mom));
		assertThat(identities.person(mom)).isEmpty();
		assertThat(db.sql("SELECT count(*) FROM authentication_method WHERE identity_id = ?").param(mom).query(Integer.class).single()).isZero();
		assertThat(CALLS).anyMatch(c -> c.startsWith("DELETE /api/v3/core/users/42/"));
		// The product services hear about it from the broker (ADR-023).
		Message event = null;
		for (int i = 0; i < 100 && (event == null || !new String(event.getBody(), StandardCharsets.UTF_8).contains(mom.toString())); i++) {
			event = rabbit.receive(TestcontainersConfiguration.SEEN, 100);
		}
		assertThat(event).isNotNull();
		assertThat(new String(event.getBody(), StandardCharsets.UTF_8)).contains("\"type\":\"identity.deleted\"").contains(mom.toString());
		assertThat(event.getMessageProperties().getReceivedRoutingKey()).isEqualTo("identity.deleted.v1");
	}

	UUID person(String name, Instant accessUntil) {
		UUID id = identities.resolve("authentik", UUID.randomUUID().toString(), name).identityId();
		db.sql("UPDATE platform_identity SET access_until = ? WHERE identity_id = ?").params(accessUntil.atOffset(ZoneOffset.UTC), id).update();
		return id;
	}

	String status(UUID id) {
		return identities.person(id).orElseThrow().status();
	}

	List<String> calls(String method, UUID id) {
		return CALLS.stream().filter(c -> c.contains("/" + method) && c.contains(id.toString())).toList();
	}

	static JsonNode tap(long from, String data) {
		return JSON.readTree("""
				{"id":"t1","from":{"id":%d},"data":"%s","message":{"message_id":7,"chat":{"id":%d}}}""".formatted(from, data, OWNER_CHAT));
	}

}
