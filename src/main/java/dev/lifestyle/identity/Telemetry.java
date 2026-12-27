package dev.lifestyle.identity;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/** Spring Boot sets up OTLP log export but installs no Logback appender; this connects the one in logback-spring.xml. */
@Component
class Telemetry implements InitializingBean {

	private final OpenTelemetry openTelemetry;

	Telemetry(OpenTelemetry openTelemetry) {
		this.openTelemetry = openTelemetry;
	}

	@Override
	public void afterPropertiesSet() {
		OpenTelemetryAppender.install(this.openTelemetry);
	}

}
