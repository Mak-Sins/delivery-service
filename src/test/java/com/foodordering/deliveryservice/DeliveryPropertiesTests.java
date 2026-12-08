package com.foodordering.deliveryservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryPropertiesTests {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withUserConfiguration(DeliveryServiceApplication.class)
			.withPropertyValues(
					"delivery.mongodb.uri=mongodb://localhost:27017/delivery",
					"delivery.rabbitmq.host=localhost",
					"delivery.rabbitmq.port=5672",
					"delivery.rabbitmq.username=guest",
					"delivery.rabbitmq.password=guest",
					"delivery.rabbitmq.publisher-confirm-timeout-millis=5000",
					"delivery.rabbitmq.topology.input-exchange=delivery.events",
					"delivery.rabbitmq.topology.input-routing-key=delivery.requested.v1",
					"delivery.rabbitmq.topology.input-queue=delivery.requests.v1",
					"delivery.rabbitmq.topology.dead-letter-exchange=delivery.dead-letter",
					"delivery.rabbitmq.topology.dead-letter-routing-key=delivery.requests.v1",
					"delivery.rabbitmq.topology.dead-letter-queue=delivery.requests.v1.dlq",
					"delivery.simulator.base-url=http://localhost:8090",
					"delivery.timeouts.connect-millis=2000",
					"delivery.timeouts.response-millis=5000",
					"delivery.retry.max-attempts=5",
					"delivery.retry.initial-backoff-millis=1000",
					"delivery.retry.max-backoff-millis=30000",
					"delivery.dispatch.enabled=false",
					"delivery.dispatch.worker-concurrency=4",
					"spring.rabbitmq.listener.simple.auto-startup=false");

	@Test
	void invalidWorkerConcurrencyRejectsApplicationStartup() {
		contextRunner
				.withPropertyValues("delivery.dispatch.worker-concurrency=0")
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void invalidSimulatorUrlRejectsApplicationStartup() {
		contextRunner
				.withPropertyValues("delivery.simulator.base-url=ftp://localhost:8090")
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void invalidMongoUriRejectsApplicationStartup() {
		contextRunner
				.withPropertyValues("delivery.mongodb.uri=http://localhost:27017/delivery")
				.run(context -> assertThat(context).hasFailed());
	}

	@Test
	void invalidRetryBackoffRangeRejectsApplicationStartup() {
		contextRunner
				.withPropertyValues(
						"delivery.retry.initial-backoff-millis=5000",
						"delivery.retry.max-backoff-millis=1000")
				.run(context -> assertThat(context).hasFailed());
	}
}
