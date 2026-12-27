package dev.lifestyle.identity;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionBlockedEvent;
import org.springframework.amqp.rabbit.connection.ConnectionUnblockedEvent;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Transactional outbox (ADR-023): an event is written in the same transaction as the change that caused it, so it is
 * never lost and never sent for a change that rolled back. The publisher sends with confirms, then deletes the row; a
 * crash in between sends it again, which consumers absorb (they are idempotent). The row keeps the trace it was
 * written in (ADR-026): sending continues that trace, and the message carries it on in its headers.
 */
@Component
class Outbox {

	private static final Logger log = LoggerFactory.getLogger(Outbox.class);

	static final String EXCHANGE = "identity";

	private record Pending(UUID eventId, String exchange, String routingKey, String body, String traceparent) {
	}

	private final JdbcClient db;

	private final RabbitTemplate rabbit;

	private final JsonMapper json;

	private final Clock clock;

	// A broker under a resource alarm blocks publishers without an error; sending then would hang this thread.
	private volatile boolean blocked;

	Outbox(JdbcClient db, RabbitTemplate rabbit, JsonMapper json, Clock clock, MeterRegistry registry) {
		this.db = db;
		this.rabbit = rabbit;
		this.json = json;
		this.clock = clock;
		// Events written but not yet sent: grows when the broker is down or blocks publishing (dashboard, ADR-026).
		Gauge.builder("outbox.pending", () -> db.sql("SELECT count(*) FROM outbox").query(Long.class).single())
			.description("Events waiting in the outbox").register(registry);
	}

	/** {@code type} like "receipt.confirmed", {@code version} 1 → routing key "receipt.confirmed.v1". */
	@Transactional(propagation = Propagation.MANDATORY)
	void add(String type, int version, UUID identityId, Object data) {
		UUID eventId = db.sql("SELECT uuidv7()").query(UUID.class).single();
		Map<String, Object> envelope = new LinkedHashMap<>();
		envelope.put("eventId", eventId);
		envelope.put("type", type);
		envelope.put("version", version);
		envelope.put("occurredAt", clock.instant());
		envelope.put("identityId", identityId);
		envelope.put("data", data);
		db.sql("INSERT INTO outbox (event_id, exchange, routing_key, body, traceparent) VALUES (?, ?, ?, ?, ?)")
			.params(eventId, EXCHANGE, type + ".v" + version, json.writeValueAsString(envelope), traceparent()).update();
	}

	@EventListener
	void blocked(ConnectionBlockedEvent event) {
		blocked = true;
		log.warn("broker blocks publishing: {}", event.getReason());
	}

	@EventListener
	void unblocked(ConnectionUnblockedEvent event) {
		blocked = false;
		log.info("broker accepts publishing again");
	}

	@Scheduled(fixedDelayString = "${identity.outbox-delay:PT2S}")
	void publish() {
		if (blocked) {
			return;
		}
		List<Pending> pending = db.sql("SELECT event_id, exchange, routing_key, body, traceparent FROM outbox ORDER BY created_at LIMIT 100")
			.query((rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5))).list();
		for (Pending event : pending) {
			// The send (an observed RabbitTemplate) becomes a span of the original trace and puts it in the headers.
			try (Scope scope = parent(event.traceparent()).makeCurrent()) {
				rabbit.invoke(ops -> {
					ops.send(event.exchange(), event.routingKey(), MessageBuilder.withBody(event.body().getBytes())
						.setContentType(MessageProperties.CONTENT_TYPE_JSON).setMessageId(event.eventId().toString())
						.setDeliveryMode(MessageDeliveryMode.PERSISTENT).build());
					ops.waitForConfirmsOrDie(5_000);
					return null;
				});
			}
			catch (Exception e) {
				// Broker down or refusing: the row stays and the next run tries again.
				log.warn("event {} not sent yet: {}", event.routingKey(), e.toString());
				return;
			}
			db.sql("DELETE FROM outbox WHERE event_id = ?").param(event.eventId()).update();
		}
	}

	private static String traceparent() {
		SpanContext span = Span.current().getSpanContext();
		return span.isValid() ? "00-" + span.getTraceId() + "-" + span.getSpanId() + "-" + span.getTraceFlags().asHex() : null;
	}

	private static Context parent(String traceparent) {
		return traceparent == null ? Context.root() : W3CTraceContextPropagator.getInstance().extract(Context.root(), traceparent, HEADER);
	}

	private static final TextMapGetter<String> HEADER = new TextMapGetter<>() {
		@Override
		public String get(String carrier, String key) {
			return "traceparent".equals(key) ? carrier : null;
		}
	};

}
