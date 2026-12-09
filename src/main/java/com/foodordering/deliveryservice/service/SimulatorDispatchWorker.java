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
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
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

	private final MongoTemplate mongoTemplate;
	private final DeliveryProperties properties;
	private final HttpClient httpClient;
	private final ObjectMapper objectMapper;
	private final TaskExecutor executor;
	private final DeliveryMetrics metrics;

	public SimulatorDispatchWorker(
			MongoTemplate mongoTemplate,
			DeliveryProperties properties,
			HttpClient simulatorDispatchHttpClient,
			ObjectMapper objectMapper,
			@Qualifier("simulatorDispatchExecutor") TaskExecutor executor,
			DeliveryMetrics metrics) {
		this.mongoTemplate = mongoTemplate;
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
		Criteria ready = new Criteria().andOperator(
				Criteria.where("status").is(SimulatorDispatchStatus.PENDING),
				Criteria.where("nextAttemptAt").lte(now));
		Criteria expiredLease = new Criteria().andOperator(
				Criteria.where("status").is(SimulatorDispatchStatus.IN_PROGRESS),
				Criteria.where("leaseUntil").lte(now));
		return mongoTemplate.findAndModify(
				Query.query(new Criteria().orOperator(ready, expiredLease))
						.with(Sort.by(
								Sort.Order.asc("nextAttemptAt"),
								Sort.Order.asc("createdAt"),
								Sort.Order.asc("_id")))
						.limit(1),
				new Update()
						.set("status", SimulatorDispatchStatus.IN_PROGRESS)
						.inc("attemptCount", 1)
						.set("leaseToken", UUID.randomUUID().toString())
						.set("leaseUntil", now.plus(leaseDuration))
						.set("updatedAt", now),
				FindAndModifyOptions.options().returnNew(true),
				SimulatorDispatchDocument.class);
	}

	private URI assignmentEndpoint() {
		return properties.simulator().baseUrl().resolve(ASSIGNMENT_PATH);
	}

	private void markDispatched(SimulatorDispatchDocument work) {
		Instant now = Instant.now();
		mongoTemplate.updateFirst(
				leaseQuery(work),
				new Update()
						.set("status", SimulatorDispatchStatus.DISPATCHED)
						.set("dispatchedAt", now)
						.set("updatedAt", now)
						.unset("leaseUntil")
						.unset("leaseToken")
						.unset("nextAttemptAt")
						.unset("lastError"),
				SimulatorDispatchDocument.class);
	}

	private void recordFailure(SimulatorDispatchDocument work, String reason) {
		Instant now = Instant.now();
		Update update = new Update()
				.set("updatedAt", now)
				.set("lastError", reason)
				.unset("leaseUntil")
				.unset("leaseToken");
		boolean exhausted = work.attemptCount() >= properties.retry().maxAttempts();
		if (exhausted) {
			update.set("status", SimulatorDispatchStatus.EXHAUSTED)
					.unset("nextAttemptAt");
		} else {
			update.set("status", SimulatorDispatchStatus.PENDING)
					.set("nextAttemptAt", now.plusMillis(backoffMillis(work.attemptCount())));
		}
		mongoTemplate.updateFirst(leaseQuery(work), update, SimulatorDispatchDocument.class);
		LOGGER.warn(
				"Simulator dispatch failed (reason={}, attempt={}/{}).",
				reason,
				work.attemptCount(),
				properties.retry().maxAttempts());
	}

	private Query leaseQuery(SimulatorDispatchDocument work) {
		return Query.query(Criteria.where("_id").is(work.id())
				.and("status").is(SimulatorDispatchStatus.IN_PROGRESS)
				.and("leaseToken").is(work.leaseToken()));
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
