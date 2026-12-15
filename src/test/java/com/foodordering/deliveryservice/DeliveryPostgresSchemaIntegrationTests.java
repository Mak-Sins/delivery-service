package com.foodordering.deliveryservice;

import java.time.Instant;
import java.sql.Timestamp;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryPostgresSchemaIntegrationTests extends AbstractMongoIntegrationTest {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@DynamicPropertySource
	static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@BeforeEach
	void clearTables() {
		jdbcTemplate.update("UPDATE drivers SET state = 'GREEN', active_assignment_id = NULL");
		jdbcTemplate.update("DELETE FROM simulator_dispatch");
		jdbcTemplate.update("DELETE FROM driver_transitions");
		jdbcTemplate.update("DELETE FROM deliveries");
		jdbcTemplate.update("DELETE FROM drivers");
	}

	@Test
	void flywayCreatesAllDeliveryOwnedTables() {
		assertThat(jdbcTemplate.queryForObject("""
				SELECT COUNT(*)
				FROM information_schema.tables
				WHERE table_schema = current_schema()
				  AND table_name IN ('deliveries', 'drivers', 'simulator_dispatch', 'driver_transitions')
				""", Integer.class)).isEqualTo(4);
	}

	@Test
	void uniqueKeysAndLocalForeignKeysAreEnforced() {
		Instant now = Instant.parse("2026-01-02T03:04:05Z");
		insertDriver("driver-01", "GREEN", null, now);
		insertPendingDelivery("delivery-01", "order-01", "event-01", now);

		assertThatThrownBy(() -> insertPendingDelivery("delivery-02", "order-01", "event-02", now))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> insertPendingDelivery("delivery-03", "order-03", "event-01", now))
				.isInstanceOf(DataIntegrityViolationException.class);

		insertAssignedDelivery("delivery-04", "order-04", "event-04", "assignment-04", "driver-01", now);
		jdbcTemplate.update("""
				UPDATE drivers
				SET state = 'YELLOW', state_version = 1, active_assignment_id = 'assignment-04'
				WHERE driver_id = 'driver-01'
				""");

		assertThatThrownBy(() -> jdbcTemplate.update("""
				INSERT INTO simulator_dispatch (
				    dispatch_id, order_id, driver_id, completion_due_at, status, attempt_count,
				    next_attempt_at, created_at, updated_at
				) VALUES ('dispatch-bad', 'missing-order', 'driver-01', ?, 'PENDING', 0, ?, ?, ?)
				""", timestamp(now), timestamp(now), timestamp(now), timestamp(now)))
				.isInstanceOf(DataIntegrityViolationException.class);

		assertThatThrownBy(() -> jdbcTemplate.update("""
				INSERT INTO driver_transitions (
				    transition_id, driver_id, expected_state_version, target_state, occurred_at
				) VALUES ('transition-bad', 'missing-driver', 0, 'GREEN', ?)
				""", timestamp(now)))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	private void insertDriver(String id, String state, String activeAssignmentId, Instant now) {
		jdbcTemplate.update("""
				INSERT INTO drivers (driver_id, city, state, state_version, state_changed_at, active_assignment_id)
				VALUES (?, 'Beograd', ?, 0, ?, ?)
				""", id, state, timestamp(now), activeAssignmentId);
	}

	private void insertPendingDelivery(String id, String orderId, String eventId, Instant now) {
		jdbcTemplate.update("""
				INSERT INTO deliveries (
				    delivery_id, order_id, event_id, delivery_city, delivery_street_name,
				    delivery_house_number, status, requested_at
				) VALUES (?, ?, ?, 'Beograd', 'Teslina', 10, 'PENDING', ?)
				""", id, orderId, eventId, timestamp(now));
	}

	private void insertAssignedDelivery(
			String id, String orderId, String eventId, String assignmentId, String driverId, Instant now) {
		jdbcTemplate.update("""
				INSERT INTO deliveries (
				    delivery_id, order_id, event_id, assignment_id, delivery_city, delivery_street_name,
				    delivery_house_number, status, requested_at, assigned_at, assigned_driver_id, completion_due_at
				) VALUES (?, ?, ?, ?, 'Beograd', 'Teslina', 10, 'ASSIGNED', ?, ?, ?, ?)
				""",
				id,
				orderId,
				eventId,
				assignmentId,
				timestamp(now),
				timestamp(now.plusSeconds(5)),
				driverId,
				timestamp(now.plusSeconds(30)));
	}

	private static Timestamp timestamp(Instant instant) {
		return Timestamp.from(instant);
	}
}
