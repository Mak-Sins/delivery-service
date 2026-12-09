package com.foodordering.deliveryservice.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

@Service
public class DriverTransitionScheduleService {

	private final MongoTemplate mongoTemplate;

	public DriverTransitionScheduleService(MongoTemplate mongoTemplate) {
		this.mongoTemplate = mongoTemplate;
	}

	public DriverTransitionScheduleOutcome scheduleNextTransition(
			String driverId,
			long expectedStateVersion,
			Instant transitionAt) {
		Objects.requireNonNull(driverId, "driverId must not be null");
		Objects.requireNonNull(transitionAt, "transitionAt must not be null");
		if (driverId.isBlank() || expectedStateVersion < 0) {
			throw new IllegalArgumentException("Driver identifier and expected state version must be valid.");
		}
		Instant persistedTransitionAt = transitionAt.truncatedTo(ChronoUnit.MILLIS);

		DriverDocument driver = mongoTemplate.findById(driverId, DriverDocument.class);
		DriverTransitionScheduleOutcome validation = validateCurrentDriver(driver, expectedStateVersion);
		if (validation != null) {
			return validation;
		}
		if (driver.nextTransitionAt() != null) {
			return driver.nextTransitionAt().equals(persistedTransitionAt)
					? DriverTransitionScheduleOutcome.IDEMPOTENT_REPLAY
					: DriverTransitionScheduleOutcome.CONFLICTING_SCHEDULE;
		}

		DriverDocument scheduledDriver = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(driverId)
								.and("stateVersion").is(expectedStateVersion)
								.and("state").in(DriverState.RED, DriverState.GREEN)
								.and("activeAssignmentId").is(null)
								.and("nextTransitionAt").is(null)),
				new Update().set("nextTransitionAt", persistedTransitionAt),
				FindAndModifyOptions.options().returnNew(true),
				DriverDocument.class);
		if (scheduledDriver != null) {
			return DriverTransitionScheduleOutcome.SCHEDULED;
		}

		DriverDocument currentDriver = mongoTemplate.findById(driverId, DriverDocument.class);
		validation = validateCurrentDriver(currentDriver, expectedStateVersion);
		if (validation != null) {
			return validation;
		}
		if (currentDriver.nextTransitionAt() != null) {
			return currentDriver.nextTransitionAt().equals(persistedTransitionAt)
					? DriverTransitionScheduleOutcome.IDEMPOTENT_REPLAY
					: DriverTransitionScheduleOutcome.CONFLICTING_SCHEDULE;
		}
		throw new TransientDataAccessResourceException(
				"Driver transition schedule changed during its conditional update.");
	}

	private static DriverTransitionScheduleOutcome validateCurrentDriver(
			DriverDocument driver,
			long expectedStateVersion) {
		if (driver == null) {
			return DriverTransitionScheduleOutcome.UNKNOWN_DRIVER;
		}
		if (driver.stateVersion() != expectedStateVersion) {
			return DriverTransitionScheduleOutcome.STALE;
		}
		if ((driver.state() != DriverState.RED && driver.state() != DriverState.GREEN)
				|| driver.activeAssignmentId() != null) {
			return DriverTransitionScheduleOutcome.REJECTED;
		}
		return null;
	}
}
