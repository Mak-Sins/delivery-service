package com.foodordering.deliveryservice.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.DriverTransitionDocument;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DriverTransitionService {

	private final MongoTemplate mongoTemplate;
	private final TransactionTemplate transactionTemplate;
	private final DeliveryAssignmentService assignmentService;

	public DriverTransitionService(
			MongoTemplate mongoTemplate,
			PlatformTransactionManager transactionManager,
			DeliveryAssignmentService assignmentService) {
		this.mongoTemplate = mongoTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
		this.assignmentService = assignmentService;
	}

	public DriverTransitionOutcome applyTransition(
			String driverId,
			String transitionId,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt) {
		return applyTransition(
				driverId,
				transitionId,
				null,
				expectedStateVersion,
				targetState,
				occurredAt,
				null);
	}

	public DriverTransitionOutcome applyTransition(
			String driverId,
			String transitionId,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
		return applyTransition(
				driverId,
				transitionId,
				null,
				expectedStateVersion,
				targetState,
				occurredAt,
				nextTransitionAt);
	}

	public DriverTransitionOutcome applyTransition(
			String driverId,
			String transitionId,
			DriverState expectedState,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
		Objects.requireNonNull(driverId, "driverId must not be null");
		Objects.requireNonNull(transitionId, "transitionId must not be null");
		Objects.requireNonNull(targetState, "targetState must not be null");
		Objects.requireNonNull(occurredAt, "occurredAt must not be null");
		if (driverId.isBlank() || transitionId.isBlank() || expectedStateVersion < 0) {
			throw new IllegalArgumentException("Driver transition identifiers and version must be valid.");
		}
		Instant persistedOccurredAt = occurredAt.truncatedTo(ChronoUnit.MILLIS);
		Instant persistedNextTransitionAt = nextTransitionAt == null
				? null
				: nextTransitionAt.truncatedTo(ChronoUnit.MILLIS);

		DriverTransitionOutcome outcome;
		try {
			outcome = transactionTemplate.execute(status -> applyWithinTransaction(
					driverId,
					transitionId,
					expectedState,
					expectedStateVersion,
					targetState,
					persistedOccurredAt,
					persistedNextTransitionAt));
		} catch (DuplicateKeyException exception) {
			DriverTransitionDocument existing = mongoTemplate.findById(
					transitionId,
					DriverTransitionDocument.class);
			if (existing == null) {
				throw exception;
			}
			outcome = isEquivalent(
					existing,
					driverId,
					expectedState,
					expectedStateVersion,
					targetState,
					persistedOccurredAt,
					persistedNextTransitionAt)
					? DriverTransitionOutcome.IDEMPOTENT_REPLAY
					: DriverTransitionOutcome.CONFLICTING_REPLAY;
		}

		if ((outcome == DriverTransitionOutcome.APPLIED
				|| outcome == DriverTransitionOutcome.IDEMPOTENT_REPLAY)
				&& targetState == DriverState.GREEN) {
			DriverDocument driver = mongoTemplate.findById(driverId, DriverDocument.class);
			if (driver != null && driver.state() == DriverState.GREEN) {
				assignmentService.assignNextPendingDelivery(driver.city());
			}
		}
		return outcome;
	}

	private DriverTransitionOutcome applyWithinTransaction(
			String driverId,
			String transitionId,
			DriverState expectedState,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
		DriverTransitionDocument existing = mongoTemplate.findById(
				transitionId,
				DriverTransitionDocument.class);
		if (existing != null) {
			return isEquivalent(
					existing,
					driverId,
					expectedState,
					expectedStateVersion,
					targetState,
					occurredAt,
					nextTransitionAt)
					? DriverTransitionOutcome.IDEMPOTENT_REPLAY
					: DriverTransitionOutcome.CONFLICTING_REPLAY;
		}

		DriverDocument driver = mongoTemplate.findById(driverId, DriverDocument.class);
		if (driver == null) {
			return DriverTransitionOutcome.UNKNOWN_DRIVER;
		}
		if (driver.stateVersion() != expectedStateVersion) {
			return DriverTransitionOutcome.STALE;
		}
		if (expectedState != null && driver.state() != expectedState) {
			return DriverTransitionOutcome.STALE;
		}
		if (driver.activeAssignmentId() != null || !isAllowedSimulatorTransition(driver.state(), targetState)) {
			return DriverTransitionOutcome.REJECTED;
		}

		Update update = new Update()
				.set("state", targetState)
				.inc("stateVersion", 1)
				.set("stateChangedAt", occurredAt);
		if (nextTransitionAt == null) {
			update.unset("nextTransitionAt");
		} else {
			update.set("nextTransitionAt", nextTransitionAt);
		}
		DriverDocument updated = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(driverId)
								.and("state").is(driver.state())
								.and("stateVersion").is(expectedStateVersion)
								.and("activeAssignmentId").is(null)),
				update,
				FindAndModifyOptions.options().returnNew(true),
				DriverDocument.class);
		if (updated == null) {
			return DriverTransitionOutcome.STALE;
		}

		mongoTemplate.insert(new DriverTransitionDocument(
				transitionId,
				driverId,
				expectedState,
				expectedStateVersion,
				targetState,
				occurredAt,
				nextTransitionAt));
		return DriverTransitionOutcome.APPLIED;
	}

	private static boolean isAllowedSimulatorTransition(DriverState currentState, DriverState targetState) {
		return (currentState == DriverState.RED && targetState == DriverState.GREEN)
				|| (currentState == DriverState.GREEN && targetState == DriverState.RED);
	}

	private static boolean isEquivalent(
			DriverTransitionDocument existing,
			String driverId,
			DriverState expectedState,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
		return existing.driverId().equals(driverId)
				&& existing.expectedState() == expectedState
				&& existing.expectedStateVersion() == expectedStateVersion
				&& existing.targetState() == targetState
				&& existing.occurredAt().equals(occurredAt)
				&& Objects.equals(existing.nextTransitionAt(), nextTransitionAt);
	}
}
