package dev.lifestyle.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Invariant 14 under concurrency: many first requests for one subject leave exactly one identity behind. */
@SpringBootTest(properties = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://unused.test/jwks")
@Import(TestcontainersConfiguration.class)
class PlatformIdentitiesTest {

	@Autowired
	PlatformIdentities identities;

	@Autowired
	JdbcClient db;

	@Test
	void concurrentFirstRequestsCreateOneIdentity() throws Exception {
		String subject = UUID.randomUUID().toString();
		int before = identityCount();
		int threads = 16;
		CountDownLatch start = new CountDownLatch(1);
		Callable<UUID> resolve = () -> {
			start.await();
			return identities.resolve("authentik", subject, "Alex").identityId();
		};

		try (var pool = Executors.newFixedThreadPool(threads)) {
			var futures = IntStream.range(0, threads).mapToObj(i -> pool.submit(resolve)).toList();
			start.countDown();
			List<UUID> ids = futures.stream().map(f -> {
				try {
					return f.get();
				}
				catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}).toList();

			assertThat(ids).containsOnly(ids.getFirst());
		}
		assertThat(identityCount()).isEqualTo(before + 1);
	}

	int identityCount() {
		return db.sql("SELECT count(*) FROM platform_identity").query(Integer.class).single();
	}

}
