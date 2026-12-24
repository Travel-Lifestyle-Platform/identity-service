package dev.lifestyle.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class AuthentikUsersTest {

	@Test
	void blockSendsTheBodyWithContentLengthNotChunked() throws Exception {
		List<String> patches = new ArrayList<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/v3/core/users/", exchange -> {
			if ("PATCH".equals(exchange.getRequestMethod())) {
				patches.add(exchange.getRequestHeaders().getFirst("Content-Length") + " "
						+ new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			}
			byte[] body = "{\"results\":[{\"pk\":17}]}".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try {
			new AuthentikUsers("http://127.0.0.1:" + server.getAddress().getPort(), "t").setActive("some-uuid", false);
		}
		finally {
			server.stop(0);
		}
		// Authentik drops a chunked PATCH body silently, so the person would stay able to sign in.
		assertThat(patches).containsExactly("19 {\"is_active\":false}");
	}

}
