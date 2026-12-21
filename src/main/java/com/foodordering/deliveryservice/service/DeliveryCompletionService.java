package com.foodordering.deliveryservice.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DeliveryCompletionService {

	private static final ZoneId BUSINESS_TIME_ZONE = ZoneId.of("Europe/Belgrade");

	private final DeliveryJdbcRepository repository;
	private final TransactionTemplate transactionTemplate;
	private final DeliveryAssignmentService assignmentService;
	private final DeliveryMetrics metrics;

	public DeliveryCompletionService(
			DeliveryJdbcRepository repository,
			PlatformTransactionManager transactionManager,
			DeliveryAssignmentService assignmentService,
			DeliveryMetrics metrics) {
		this.repository = repository;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.assignmentService = assignmentService;
		this.metrics = metrics;
	}

	public DeliveryCompletionOutcome complete(String assignmentId) {
		return complete(assignmentId, null, Instant.now());
	}

	public DeliveryCompletionOutcome complete(
			String assignmentId,
			String completionEventId,
			Instant completedAt) {
		Objects.requireNonNull(assignmentId, "assignmentId must not be null");
		Objects.requireNonNull(completedAt, "completedAt must not be null");
		if (assignmentId.isBlank()) {
			throw new IllegalArgumentException("Assignment ID must not be blank.");
		}
		if (completionEventId != null && completionEventId.isBlank()) {
			throw new IllegalArgumentException("Completion event ID must not be blank.");
		}
		Instant persistedCompletedAt = completedAt.truncatedTo(ChronoUnit.MILLIS);

		DeliveryCompletionOutcome outcome =
				transactionTemplate.execute(status -> completeWithinTransaction(
						assignmentId,
						completionEventId,
						persistedCompletedAt));
		if (outcome == DeliveryCompletionOutcome.COMPLETED) {
			metrics.recordCompletedDelivery();
			DeliveryDocument delivery = repository.findDeliveryByAssignmentId(assignmentId);
			if (delivery != null && delivery.assignedAt() != null) {
				metrics.recordDeliveryDuration(Duration.between(
						delivery.assignedAt(),
						persistedCompletedAt));
			}
		}
		if (outcome == DeliveryCompletionOutcome.COMPLETED
				|| outcome == DeliveryCompletionOutcome.ALREADY_COMPLETED) {
			DeliveryDocument delivery = repository.findDeliveryByAssignmentId(assignmentId);
			DriverDocument driver = delivery == null || delivery.assignedDriverId() == null
					? null
					: repository.findDriverById(delivery.assignedDriverId());
			if (driver != null && driver.state() == DriverState.GREEN) {
				assignmentService.assignNextPendingDelivery(driver.city());
			}
		}
		return outcome;
	}

	private DeliveryCompletionOutcome completeWithinTransaction(
			String assignmentId,
			String completionEventId,
			Instant completedAt) {
		DeliveryDocument delivery = repository.findDeliveryByAssignmentIdForUpdate(assignmentId);
		if (delivery == null) {
			return DeliveryCompletionOutcome.UNKNOWN_ASSIGNMENT;
		}
		if (delivery.status() == DeliveryStatus.COMPLETED) {
			if (completionEventId == null) {
				return DeliveryCompletionOutcome.ALREADY_COMPLETED;
			}
			return completionEventId.equals(delivery.completionEventId())
							&& completedAt.equals(delivery.completedAt())
					? DeliveryCompletionOutcome.ALREADY_COMPLETED
					: DeliveryCompletionOutcome.CONFLICTING_REPLAY;
		}
		if (delivery.status() != DeliveryStatus.ASSIGNED || delivery.assignedDriverId() == null) {
			return DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH;
		}

		DriverDocument driver = repository.findDriverByIdForUpdate(delivery.assignedDriverId());
		if (driver == null
				|| driver.state() != DriverState.YELLOW
				|| !assignmentId.equals(driver.activeAssignmentId())) {
			return DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH;
		}

		if (repository.releaseDriver(driver.id(), assignmentId, completedAt) != 1) {
			return DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH;
		}

		if (repository.completeDelivery(
				delivery.id(),
				assignmentId,
				driver.id(),
				completionEventId,
				completedAt) != 1) {
			throw new TransientDataAccessResourceException(
					"Delivery assignment changed while its completion was being applied.");
		}

		LocalDate completionDate = completedAt.atZone(BUSINESS_TIME_ZONE).toLocalDate();
		if (repository.incrementDriverDailyCompletionCount(driver.id(), completionDate) != 1) {
			throw new TransientDataAccessResourceException(
					"Driver daily completion count changed while its delivery was being completed.");
		}

		return DeliveryCompletionOutcome.COMPLETED;
	}
}
