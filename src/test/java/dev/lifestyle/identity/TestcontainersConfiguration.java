package dev.lifestyle.identity;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:19"));
	}

	@Bean
	@ServiceConnection
	RabbitMQContainer rabbitContainer() {
		return new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.4.2-management-alpine"));
	}

	/** Sees what identity-service publishes (the real topology comes from platform-infrastructure). */
	static final String SEEN = "test.identity-events";

	@Bean
	Declarables topology() {
		TopicExchange identity = new TopicExchange("identity");
		Queue seen = new Queue(SEEN);
		return new Declarables(identity, seen, BindingBuilder.bind(seen).to(identity).with("#"));
	}

}
