package com.foodordering.deliveryservice.service;

import java.time.Instant;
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
		Objects.requireNonNull(assignmentId, "assignmentId must not be null");
		if (assignmentId.isBlank()) {
			throw new IllegalArgumentException("Assignment ID must not be blank.");
		}

		DeliveryCompletionOutcome outcome =
				transactionTemplate.execute(status -> completeWithinTransaction(assignmentId));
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

	private DeliveryCompletionOutcome completeWithinTransaction(String assignmentId) {
		DeliveryDocument delivery = findDeliveryByAssignmentId(assignmentId);
		if (delivery == null) {
			return DeliveryCompletionOutcome.UNKNOWN_ASSIGNMENT;
		}
		if (delivery.status() == DeliveryStatus.COMPLETED) {
			return DeliveryCompletionOutcome.ALREADY_COMPLETED;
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

		Instant completedAt = Instant.now();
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
				new Update().set("status", DeliveryStatus.COMPLETED),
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
