package com.foodordering.deliveryservice.config;

import java.net.URI;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "delivery")
public record DeliveryProperties(
		@Valid @NotNull Mongo mongodb,
		@Valid @NotNull RabbitMq rabbitmq,
		@Valid @NotNull Simulator simulator,
		@Valid @NotNull Timeouts timeouts,
		@Valid @NotNull Retry retry,
		@Valid @NotNull Dispatch dispatch) {

	public record Mongo(@NotNull URI uri) {

		@AssertTrue(message = "delivery.mongodb.uri must use mongodb or mongodb+srv and include a host")
		public boolean isSupportedUri() {
			return uri != null
					&& ("mongodb".equalsIgnoreCase(uri.getScheme())
							|| "mongodb+srv".equalsIgnoreCase(uri.getScheme()))
					&& uri.getHost() != null
					&& !uri.getHost().isBlank();
		}
	}

	public record RabbitMq(
			@NotBlank String host,
			@Min(1) @Max(65535) int port,
			@NotBlank String username,
			@NotBlank String password,
			@Min(1) @Max(120000) long publisherConfirmTimeoutMillis,
			@Valid @NotNull Topology topology) {
	}

	public record Topology(
			@NotBlank String inputExchange,
			@NotBlank String inputRoutingKey,
			@NotBlank String inputQueue,
			@NotBlank String deadLetterExchange,
			@NotBlank String deadLetterRoutingKey,
			@NotBlank String deadLetterQueue) {

		@AssertTrue(message = "Delivery input and dead-letter queues must be distinct.")
		public boolean areQueueNamesDistinct() {
			return inputQueue == null || deadLetterQueue == null || !inputQueue.equals(deadLetterQueue);
		}
	}

	public record Simulator(@NotNull URI baseUrl) {

		@AssertTrue(message = "delivery.simulator.base-url must be an HTTP or HTTPS URL with a host")
		public boolean isHttpUrl() {
			return baseUrl != null
					&& ("http".equalsIgnoreCase(baseUrl.getScheme())
							|| "https".equalsIgnoreCase(baseUrl.getScheme()))
					&& baseUrl.getHost() != null
					&& !baseUrl.getHost().isBlank();
		}
	}

	public record Timeouts(
			@Min(1) @Max(120000) long connectMillis,
			@Min(1) @Max(120000) long responseMillis) {
	}

	public record Retry(
			@Min(1) @Max(20) int maxAttempts,
			@Min(1) @Max(60000) long initialBackoffMillis,
			@Min(1) @Max(300000) long maxBackoffMillis) {

		@AssertTrue(message = "delivery.retry.max-backoff-millis must be at least initial-backoff-millis")
		public boolean isBackoffRangeValid() {
			return maxBackoffMillis >= initialBackoffMillis;
		}
	}

	public record Dispatch(boolean enabled, @Min(1) @Max(64) int workerConcurrency) {
	}
}
