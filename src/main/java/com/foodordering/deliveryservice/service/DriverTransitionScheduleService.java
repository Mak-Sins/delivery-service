package com.foodordering.deliveryservice.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Service;

@Service
public class DriverTransitionScheduleService {

	private final DeliveryJdbcRepository repository;

	public DriverTransitionScheduleService(DeliveryJdbcRepository repository) {
		this.repository = repository;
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

		DriverDocument driver = repository.findDriverById(driverId);
		DriverTransitionScheduleOutcome validation = validateCurrentDriver(driver, expectedStateVersion);
		if (validation != null) {
			return validation;
		}
		if (driver.nextTransitionAt() != null) {
			return scheduleExistingDeadline(
					driver, expectedStateVersion, persistedTransitionAt);
		}

		if (repository.scheduleNextTransition(driverId, expectedStateVersion, persistedTransitionAt) == 1) {
			return DriverTransitionScheduleOutcome.SCHEDULED;
		}

		DriverDocument currentDriver = repository.findDriverById(driverId);
		validation = validateCurrentDriver(currentDriver, expectedStateVersion);
		if (validation != null) {
			return validation;
		}
		if (currentDriver.nextTransitionAt() != null) {
			return scheduleExistingDeadline(
					currentDriver, expectedStateVersion, persistedTransitionAt);
		}
		throw new TransientDataAccessResourceException(
				"Driver transition schedule changed during its conditional update.");
	}

	private DriverTransitionScheduleOutcome scheduleExistingDeadline(
			DriverDocument driver,
			long expectedStateVersion,
			Instant persistedTransitionAt) {
		Instant existingDeadline = driver.nextTransitionAt();
		if (existingDeadline.equals(persistedTransitionAt)) {
			return DriverTransitionScheduleOutcome.IDEMPOTENT_REPLAY;
		}
		if (existingDeadline.isAfter(Instant.now())
				|| !persistedTransitionAt.isAfter(existingDeadline)) {
			return DriverTransitionScheduleOutcome.CONFLICTING_SCHEDULE;
		}

		return repository.replaceTransitionDeadline(
						driver.id(),
						expectedStateVersion,
						existingDeadline,
						persistedTransitionAt) == 1
				? DriverTransitionScheduleOutcome.SCHEDULED
				: DriverTransitionScheduleOutcome.CONFLICTING_SCHEDULE;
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
