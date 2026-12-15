package com.foodordering.deliveryservice.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.foodordering.deliveryservice.config.DeliveryProperties;
import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.DispatchOutcome;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
		prefix = "delivery.dispatch",
		name = "enabled",
		havingValue = "true",
		matchIfMissing = true)
public class SimulatorDispatchWorker {

	private static final Logger LOGGER = LoggerFactory.getLogger(SimulatorDispatchWorker.class);
	private static final URI ASSIGNMENT_PATH = URI.create("/internal/v1/assignments");
	private static final long SCHEDULER_POLL_MILLIS = 250;
	private static final long LEASE_BUFFER_MILLIS = 1000;

	private final DeliveryJdbcRepository repository;
	private final DeliveryProperties properties;
	private final HttpClient httpClient;
	private final ObjectMapper objectMapper;
	private final TaskExecutor executor;
	private final DeliveryMetrics metrics;

	public SimulatorDispatchWorker(
			DeliveryJdbcRepository repository,
			DeliveryProperties properties,
			HttpClient simulatorDispatchHttpClient,
			ObjectMapper objectMapper,
			@Qualifier("simulatorDispatchExecutor") TaskExecutor executor,
			DeliveryMetrics metrics) {
		this.repository = repository;
		this.properties = properties;
		this.httpClient = simulatorDispatchHttpClient;
		this.objectMapper = objectMapper;
		this.executor = executor;
		this.metrics = metrics;
	}

	@Scheduled(fixedDelay = SCHEDULER_POLL_MILLIS)
	public void scheduleAvailableWork() {
		for (int worker = 0; worker < properties.dispatch().workerConcurrency(); worker++) {
			try {
				executor.execute(this::dispatchNext);
			} catch (TaskRejectedException exception) {
				return;
			}
		}
	}

	private void dispatchNext() {
		SimulatorDispatchDocument work = claimNext();
		if (work == null) {
			return;
		}

		long requestStartedAt = 0;
		try {
			byte[] body = objectMapper.writeValueAsBytes(new SimulatorAssignmentRequest(
					work.id(),
					work.orderId(),
					work.driverId(),
					work.completionDueAt()));
			HttpRequest request = HttpRequest.newBuilder(assignmentEndpoint())
					.timeout(Duration.ofMillis(properties.timeouts().responseMillis()))
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofByteArray(body))
					.build();
			requestStartedAt = System.nanoTime();
			HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
			if (response.statusCode() != 202) {
				metrics.recordSimulatorDispatch(DispatchOutcome.REJECTED);
				recordFailure(work, "HTTP_STATUS_" + response.statusCode());
				return;
			}
			metrics.recordSimulatorDispatch(DispatchOutcome.ACCEPTED);
			markDispatched(work);
		} catch (JacksonException exception) {
			metrics.recordSimulatorDispatch(DispatchOutcome.SERIALIZATION_ERROR);
			recordFailure(work, "REQUEST_SERIALIZATION_FAILED");
		} catch (IOException exception) {
			metrics.recordSimulatorDispatch(
					exception instanceof HttpTimeoutException ? DispatchOutcome.TIMEOUT : DispatchOutcome.IO_ERROR);
			recordFailure(work, exception.getClass().getSimpleName());
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			metrics.recordSimulatorDispatch(DispatchOutcome.INTERRUPTED);
			LOGGER.warn("Simulator dispatch was interrupted; its lease will allow recovery after restart.");
		} finally {
			if (requestStartedAt != 0) {
				metrics.recordSimulatorHttpDuration(Duration.ofNanos(System.nanoTime() - requestStartedAt));
			}
		}
	}

	private SimulatorDispatchDocument claimNext() {
		Instant now = Instant.now();
		Duration leaseDuration = Duration.ofMillis(
				properties.timeouts().connectMillis()
						+ properties.timeouts().responseMillis()
						+ LEASE_BUFFER_MILLIS);
		return repository.claimNextDispatch(
				now,
				now.plus(leaseDuration),
				UUID.randomUUID().toString());
	}

	private URI assignmentEndpoint() {
		return properties.simulator().baseUrl().resolve(ASSIGNMENT_PATH);
	}

	private void markDispatched(SimulatorDispatchDocument work) {
		Instant now = Instant.now();
		repository.markDispatchDispatched(work, now);
	}

	private void recordFailure(SimulatorDispatchDocument work, String reason) {
		Instant now = Instant.now();
		boolean exhausted = work.attemptCount() >= properties.retry().maxAttempts();
		repository.recordDispatchFailure(
				work,
				exhausted ? SimulatorDispatchStatus.EXHAUSTED : SimulatorDispatchStatus.PENDING,
				exhausted ? null : now.plusMillis(backoffMillis(work.attemptCount())),
				now,
				reason);
		LOGGER.warn(
				"Simulator dispatch failed (reason={}, attempt={}/{}).",
				reason,
				work.attemptCount(),
				properties.retry().maxAttempts());
	}

	private long backoffMillis(int attemptCount) {
		long delay = properties.retry().initialBackoffMillis();
		long maximum = properties.retry().maxBackoffMillis();
		for (int attempt = 1; attempt < attemptCount && delay < maximum; attempt++) {
			delay = delay > maximum / 2 ? maximum : delay * 2;
		}
		return Math.min(delay, maximum);
	}
}
