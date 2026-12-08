package com.foodordering.deliveryservice.service;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;
import com.mongodb.MongoException;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

@Service
public class DeliveryAssignmentService {

	private static final int MAX_TRANSACTION_ATTEMPTS = 5;
	private static final long MIN_COMPLETION_SECONDS = 15;
	private static final long MAX_COMPLETION_SECONDS = 40;

	private final MongoTemplate mongoTemplate;
	private final TransactionTemplate transactionTemplate;

	public DeliveryAssignmentService(
			MongoTemplate mongoTemplate,
			PlatformTransactionManager transactionManager) {
		this.mongoTemplate = mongoTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public boolean assignNextPendingDelivery(String city) {
		for (int attempt = 1; attempt <= MAX_TRANSACTION_ATTEMPTS; attempt++) {
			try {
				return Boolean.TRUE.equals(
						transactionTemplate.execute(status -> assignWithinTransaction(city)));
			} catch (AssignmentRaceException exception) {
				if (attempt == MAX_TRANSACTION_ATTEMPTS) {
					throw new TransientDataAccessResourceException(
							"Could not assign a pending delivery after concurrent state changes.",
							exception);
				}
			} catch (DataAccessException exception) {
				if (!isTransientTransactionFailure(exception) || attempt == MAX_TRANSACTION_ATTEMPTS) {
					throw exception;
				}
			}
		}

		throw new IllegalStateException("Delivery assignment retry loop exited unexpectedly.");
	}

	private boolean assignWithinTransaction(String city) {
		DeliveryDocument pendingDelivery = mongoTemplate.findOne(
				Query.query(Criteria.where("address.city").is(city)
								.and("status").is(DeliveryStatus.PENDING))
						.with(Sort.by(
								Sort.Order.asc("requestedAt"),
								Sort.Order.asc("_id")))
						.limit(1),
				DeliveryDocument.class);
		if (pendingDelivery == null) {
			return false;
		}

		Instant assignedAt = Instant.now();
		Instant completionDueAt = assignedAt.plusSeconds(
				ThreadLocalRandom.current().nextLong(MIN_COMPLETION_SECONDS, MAX_COMPLETION_SECONDS + 1));
		String assignmentId = UUID.randomUUID().toString();
		DriverDocument driver = mongoTemplate.findAndModify(
				Query.query(Criteria.where("city").is(city)
								.and("state").is(DriverState.GREEN)
								.and("activeAssignmentId").is(null))
						.with(Sort.by(Sort.Order.asc("_id"))),
				new Update()
						.set("state", DriverState.YELLOW)
						.inc("stateVersion", 1)
						.set("stateChangedAt", assignedAt)
						.set("nextTransitionAt", completionDueAt)
						.set("activeAssignmentId", assignmentId),
				FindAndModifyOptions.options().returnNew(true),
				DriverDocument.class);
		if (driver == null) {
			return false;
		}

		DeliveryDocument assignedDelivery = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(pendingDelivery.id())
								.and("status").is(DeliveryStatus.PENDING)),
				new Update()
						.set("status", DeliveryStatus.ASSIGNED)
						.set("assignmentId", assignmentId)
						.set("assignedAt", assignedAt)
						.set("assignedDriverId", driver.id())
						.set("completionDueAt", completionDueAt),
				FindAndModifyOptions.options().returnNew(true),
				DeliveryDocument.class);
		if (assignedDelivery == null) {
			throw new AssignmentRaceException();
		}

		mongoTemplate.insert(new SimulatorDispatchDocument(
				assignmentId,
				assignedDelivery.orderId(),
				driver.id(),
				completionDueAt,
				SimulatorDispatchStatus.PENDING,
				0,
				assignedAt,
				null,
				null,
				assignedAt,
				assignedAt,
				null,
				null));

		return true;
	}

	private static boolean isTransientTransactionFailure(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof MongoException mongoException
					&& (mongoException.hasErrorLabel("TransientTransactionError")
							|| mongoException.getCode() == 112)) {
				return true;
			}
		}
		return false;
	}

	private static final class AssignmentRaceException extends RuntimeException {
	}
}
