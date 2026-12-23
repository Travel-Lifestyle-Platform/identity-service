package dev.lifestyle.identity;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Reminds the owner in Telegram with one-tap buttons (extend / block / delete) and handles the taps.
 * Long polling (outbound only), so the cluster needs no public URL. Sends only the display name and the date.
 */
@Component
@ConditionalOnProperty("telegram.bot-token")
class TelegramOwnerBot implements AccessLifecycle.OwnerNotifier {

	private static final Logger log = LoggerFactory.getLogger(TelegramOwnerBot.class);
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
	private static final int POLL_SECONDS = 25;

	private final RestClient http;
	private final long ownerChatId;
	private final AccessLifecycle access;
	private final PlatformIdentities identities;
	private long offset;

	TelegramOwnerBot(@Value("${telegram.api-url:https://api.telegram.org}") String apiUrl,
			@Value("${telegram.bot-token}") String token, @Value("${telegram.owner-chat-id}") long ownerChatId,
			@Lazy AccessLifecycle access, PlatformIdentities identities) {
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
		factory.setReadTimeout(Duration.ofSeconds(POLL_SECONDS + 10));
		// The token is part of every URL: never log request URLs from this client.
		this.http = RestClient.builder().baseUrl(apiUrl + "/bot" + token).requestFactory(factory).build();
		this.ownerChatId = ownerChatId;
		this.access = access;
		this.identities = identities;
	}

	@Override
	public void remind(PlatformIdentities.Person person, int daysLeft) {
		String date = DATE.format(person.accessUntil());
		String text = daysLeft > 0 ? "Access for %s ends in %d day%s (%s).".formatted(person.displayName(), daysLeft, daysLeft == 1 ? "" : "s", date)
				: daysLeft == 0 ? "Access for %s ends today (%s).".formatted(person.displayName(), date)
				: "Access for %s ended on %s. It still works for %d more day%s, then it is blocked."
					.formatted(person.displayName(), date, AccessPolicy.GRACE.toDays() + daysLeft, AccessPolicy.GRACE.toDays() + daysLeft == 1 ? "" : "s");
		send(text, actions(person.identityId(), true));
	}

	@Override
	public void blocked(PlatformIdentities.Person person) {
		send("Access for %s is now blocked (ended %s). Their data is kept.".formatted(person.displayName(), DATE.format(person.accessUntil())),
				actions(person.identityId(), false));
	}

	@Scheduled(fixedDelay = 1000)
	void poll() {
		JsonNode updates;
		try {
			updates = call("getUpdates", Map.of("offset", offset, "timeout", POLL_SECONDS, "allowed_updates", List.of("callback_query"))).path("result");
		}
		catch (TelegramFailed e) {
			log.warn(e.getMessage());
			return;
		}
		for (JsonNode update : updates) {
			offset = update.path("update_id").asLong() + 1;
			JsonNode tap = update.path("callback_query");
			if (!tap.isMissingNode()) {
				handle(tap);
			}
		}
	}

	void handle(JsonNode tap) {
		String tapId = tap.path("id").asString();
		// Only the owner's own Telegram account may act; anyone else who finds the bot is ignored.
		if (tap.path("from").path("id").asLong() != ownerChatId) {
			answer(tapId, "Not allowed");
			return;
		}
		String[] data = tap.path("data").asString().split(":", 2);
		long chat = tap.path("message").path("chat").path("id").asLong();
		long message = tap.path("message").path("message_id").asLong();
		try {
			UUID id = UUID.fromString(data[1]);
			String name = identities.person(id).map(PlatformIdentities.Person::displayName).orElse("this person");
			switch (data[0]) {
				case "x" -> edit(chat, message, "Extended: %s until %s.".formatted(name, DATE.format(access.extend(id))), null);
				case "b" -> {
					access.block(id);
					edit(chat, message, "Blocked: %s. Their data is kept.".formatted(name), actions(id, false));
				}
				case "d" -> edit(chat, message, "Delete %s and all their data? This cannot be undone.".formatted(name),
						List.of(List.of(button("Yes, delete", "D:" + id), button("Cancel", "c:" + id))));
				case "D" -> {
					access.delete(id);
					edit(chat, message, "Deleted: %s and their data.".formatted(name), null);
				}
				case "c" -> edit(chat, message, "Nothing changed for %s.".formatted(name), actions(id, true));
				default -> {
				}
			}
			answer(tapId, "Done");
		}
		catch (AccessLifecycle.UnknownPerson | IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
			answer(tapId, "Already gone");
			edit(chat, message, "This person no longer exists.", null);
		}
		catch (TelegramFailed e) {
			log.warn(e.getMessage());
		}
		catch (RuntimeException e) {
			log.error("Owner action {} failed", data[0], e);
			answer(tapId, "Failed, try again");
		}
	}

	private static List<List<Map<String, String>>> actions(UUID id, boolean canBlock) {
		var extend = button("Extend 6 months", "x:" + id);
		var delete = button("Delete with data", "d:" + id);
		return canBlock ? List.of(List.of(extend), List.of(button("Block now", "b:" + id), delete)) : List.of(List.of(extend, delete));
	}

	private static Map<String, String> button(String text, String data) {
		return Map.of("text", text, "callback_data", data);
	}

	private void send(String text, List<List<Map<String, String>>> keyboard) {
		call("sendMessage", Map.of("chat_id", ownerChatId, "text", text, "reply_markup", Map.of("inline_keyboard", keyboard)));
	}

	private void edit(long chat, long message, String text, List<List<Map<String, String>>> keyboard) {
		var body = new HashMap<String, Object>(Map.of("chat_id", chat, "message_id", message, "text", text));
		body.put("reply_markup", Map.of("inline_keyboard", keyboard == null ? List.of() : keyboard));
		call("editMessageText", body);
	}

	private void answer(String tapId, String text) {
		call("answerCallbackQuery", Map.of("callback_query_id", tapId, "text", text));
	}

	/** Every Telegram call goes through here: errors keep only the method name, because the URL contains the bot token (PB-SEC-10). */
	private JsonNode call(String method, Object body) {
		try {
			return http.post().uri("/" + method).body(body).retrieve().body(JsonNode.class);
		}
		catch (RuntimeException e) {
			throw new TelegramFailed(method, e);
		}
	}

	static final class TelegramFailed extends RuntimeException {

		TelegramFailed(String method, RuntimeException cause) {
			super("Telegram " + method + " failed: " + cause.getClass().getSimpleName(), null, false, false);
		}

	}

}
