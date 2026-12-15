package com.foodordering.deliveryservice;

import java.time.Instant;
import java.util.UUID;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.springframework.jdbc.core.JdbcTemplate;

final class DeliveryTestData {

	private DeliveryTestData() {
	}

	static void clearWorkflowData(JdbcTemplate jdbcTemplate) {
		Instant now = Instant.now();
		jdbcTemplate.update("""
				UPDATE drivers
				SET state = 'RED',
				    state_version = 0,
				    state_changed_at = ?,
				    next_transition_at = ?,
				    active_assignment_id = NULL
				""", timestamp(now), timestamp(now.plusSeconds(30)));
		jdbcTemplate.update("DELETE FROM simulator_dispatch");
		jdbcTemplate.update("DELETE FROM driver_transitions");
		jdbcTemplate.update("DELETE FROM driver_daily_completions");
		jdbcTemplate.update("DELETE FROM deliveries");
	}

	static void createPendingDelivery(
			DeliveryJdbcRepository repository,
			String orderId,
			String eventId,
			String city,
			Instant requestedAt) {
		repository.insertDelivery(new DeliveryDocument(
				UUID.randomUUID().toString(),
				orderId,
				eventId,
				null,
				new DeliveryAddress(city, "Teslina", 10),
				DeliveryStatus.PENDING,
				requestedAt,
				null,
				null,
				null,
				null,
				null));
	}

	static void createAssignedDelivery(
			DeliveryJdbcRepository repository,
			String orderId,
			String eventId,
			String assignmentId,
			String driverId) {
		Instant assignedAt = Instant.now();
		repository.insertDelivery(new DeliveryDocument(
				UUID.randomUUID().toString(),
				orderId,
				eventId,
				assignmentId,
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.ASSIGNED,
				assignedAt.minusSeconds(30),
				assignedAt,
				driverId,
				assignedAt.plusSeconds(30),
				null,
				null));
	}

	static void setDriver(
			JdbcTemplate jdbcTemplate,
			String driverId,
			DriverState state,
			long stateVersion,
			Instant stateChangedAt,
			Instant nextTransitionAt,
			String activeAssignmentId) {
		jdbcTemplate.update("""
				UPDATE drivers
				SET state = ?,
				    state_version = ?,
				    state_changed_at = ?,
				    next_transition_at = ?,
				    active_assignment_id = ?
				WHERE driver_id = ?
				""",
				state.name(),
				stateVersion,
				timestamp(stateChangedAt),
				timestamp(nextTransitionAt),
				activeAssignmentId,
				driverId);
	}

	static long deliveryCount(JdbcTemplate jdbcTemplate) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deliveries", Long.class);
	}

	private static java.sql.Timestamp timestamp(Instant instant) {
		return instant == null ? null : java.sql.Timestamp.from(instant);
	}
}
