package com.foodordering.deliveryservice.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DeliveryCompletionService {

	private final MongoTemplate mongoTemplate;
	private final TransactionTemplate transactionTemplate;
	private final DeliveryAssignmentService assignmentService;

	public DeliveryCompletionService(
			MongoTemplate mongoTemplate,
			PlatformTransactionManager transactionManager,
			DeliveryAssignmentService assignmentService) {
		this.mongoTemplate = mongoTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.assignmentService = assignmentService;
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
		if (outcome == DeliveryCompletionOutcome.COMPLETED
				|| outcome == DeliveryCompletionOutcome.ALREADY_COMPLETED) {
			DeliveryDocument delivery = findDeliveryByAssignmentId(assignmentId);
			DriverDocument driver = delivery == null || delivery.assignedDriverId() == null
					? null
					: mongoTemplate.findById(delivery.assignedDriverId(), DriverDocument.class);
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
		DeliveryDocument delivery = findDeliveryByAssignmentId(assignmentId);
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

		DriverDocument driver = mongoTemplate.findById(delivery.assignedDriverId(), DriverDocument.class);
		if (driver == null
				|| driver.state() != DriverState.YELLOW
				|| !assignmentId.equals(driver.activeAssignmentId())) {
			return DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH;
		}

		DriverDocument releasedDriver = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(driver.id())
								.and("state").is(DriverState.YELLOW)
								.and("activeAssignmentId").is(assignmentId)),
				new Update()
						.set("state", DriverState.GREEN)
						.inc("stateVersion", 1)
						.set("stateChangedAt", completedAt)
						.unset("nextTransitionAt")
						.unset("activeAssignmentId"),
				FindAndModifyOptions.options().returnNew(true),
				DriverDocument.class);
		if (releasedDriver == null) {
			return DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH;
		}

		DeliveryDocument completedDelivery = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(delivery.id())
								.and("status").is(DeliveryStatus.ASSIGNED)
								.and("assignmentId").is(assignmentId)
								.and("assignedDriverId").is(driver.id())),
				new Update()
						.set("status", DeliveryStatus.COMPLETED)
						.set("completionEventId", completionEventId)
						.set("completedAt", completedAt),
				FindAndModifyOptions.options().returnNew(true),
				DeliveryDocument.class);
		if (completedDelivery == null) {
			throw new TransientDataAccessResourceException(
					"Delivery assignment changed while its completion was being applied.");
		}

		return DeliveryCompletionOutcome.COMPLETED;
	}

	private DeliveryDocument findDeliveryByAssignmentId(String assignmentId) {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("assignmentId").is(assignmentId)),
				DeliveryDocument.class);
	}
}
