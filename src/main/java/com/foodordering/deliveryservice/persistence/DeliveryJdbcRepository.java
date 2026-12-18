package com.foodordering.deliveryservice.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class DeliveryJdbcRepository {

	private static final RowMapper<DeliveryDocument> DELIVERY_ROW_MAPPER = DeliveryJdbcRepository::mapDelivery;
	private static final RowMapper<DeliveryActivityRecord> DELIVERY_ACTIVITY_ROW_MAPPER =
			DeliveryJdbcRepository::mapDeliveryActivity;
	private static final RowMapper<DriverDocument> DRIVER_ROW_MAPPER = DeliveryJdbcRepository::mapDriver;
	private static final RowMapper<SimulatorDispatchDocument> DISPATCH_ROW_MAPPER =
			DeliveryJdbcRepository::mapDispatch;
	private static final RowMapper<DriverTransitionDocument> TRANSITION_ROW_MAPPER =
			DeliveryJdbcRepository::mapTransition;

	private final JdbcTemplate jdbcTemplate;

	public DeliveryJdbcRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public DeliveryDocument findDeliveryByEventId(String eventId) {
		return queryOne(
				"SELECT * FROM deliveries WHERE event_id = ?",
				DELIVERY_ROW_MAPPER,
				eventId);
	}

	public DeliveryDocument findDeliveryById(String deliveryId) {
		return queryOne(
				"SELECT * FROM deliveries WHERE delivery_id = ?",
				DELIVERY_ROW_MAPPER,
				deliveryId);
	}

	public DeliveryDocument findDeliveryByOrderId(String orderId) {
		return queryOne(
				"SELECT * FROM deliveries WHERE order_id = ?",
				DELIVERY_ROW_MAPPER,
				orderId);
	}

	public DeliveryDocument findDeliveryByAssignmentId(String assignmentId) {
		return queryOne(
				"SELECT * FROM deliveries WHERE assignment_id = ?",
				DELIVERY_ROW_MAPPER,
				assignmentId);
	}

	public DeliveryDocument findDeliveryByAssignmentIdForUpdate(String assignmentId) {
		return queryOne(
				"SELECT * FROM deliveries WHERE assignment_id = ? FOR UPDATE",
				DELIVERY_ROW_MAPPER,
				assignmentId);
	}

	public DeliveryDocument findPendingDeliveryForUpdate(String city) {
		return queryOne("""
				SELECT *
				FROM deliveries
				WHERE delivery_city = ? AND status = 'PENDING'
				ORDER BY requested_at, delivery_id
				LIMIT 1
				FOR UPDATE SKIP LOCKED
				""", DELIVERY_ROW_MAPPER, city);
	}

	public int insertDelivery(DeliveryDocument delivery) {
		return jdbcTemplate.update("""
				INSERT INTO deliveries (
				    delivery_id, order_id, event_id, assignment_id, delivery_city,
				    delivery_street_name, delivery_house_number, status, requested_at,
				    assigned_at, assigned_driver_id, completion_due_at, completion_event_id, completed_at
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""",
				delivery.id(),
				delivery.orderId(),
				delivery.eventId(),
				delivery.assignmentId(),
				delivery.address().city(),
				delivery.address().streetName(),
				delivery.address().houseNumber(),
				delivery.status().name(),
				timestamp(delivery.requestedAt()),
				timestamp(delivery.assignedAt()),
				delivery.assignedDriverId(),
				timestamp(delivery.completionDueAt()),
				delivery.completionEventId(),
				timestamp(delivery.completedAt()));
	}

	public DriverDocument findDriverById(String driverId) {
		return queryOne(
				"SELECT * FROM drivers WHERE driver_id = ?",
				DRIVER_ROW_MAPPER,
				driverId);
	}

	public DriverDocument findDriverByIdForUpdate(String driverId) {
		return queryOne(
				"SELECT * FROM drivers WHERE driver_id = ? FOR UPDATE",
				DRIVER_ROW_MAPPER,
				driverId);
	}

	public int insertDriver(DriverDocument driver) {
		return jdbcTemplate.update("""
				INSERT INTO drivers (
				    driver_id, city, state, state_version, state_changed_at,
				    next_transition_at, active_assignment_id
				) VALUES (?, ?, ?, ?, ?, ?, ?)
				""",
				driver.id(),
				driver.city(),
				driver.state().name(),
				driver.stateVersion(),
				timestamp(driver.stateChangedAt()),
				timestamp(driver.nextTransitionAt()),
				driver.activeAssignmentId());
	}

	public DriverDocument findAvailableDriverForUpdate(String city) {
		return queryOne("""
				SELECT d.*
				FROM drivers d
				LEFT JOIN driver_daily_completions daily
				  ON daily.driver_id = d.driver_id
				 AND daily.completion_date =
				     (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Belgrade')::date
				WHERE d.city = ?
				  AND d.state = 'GREEN'
				  AND d.active_assignment_id IS NULL
				ORDER BY COALESCE(daily.completed_count, 0), d.state_changed_at, d.driver_id
				LIMIT 1
				FOR UPDATE OF d SKIP LOCKED
				""", DRIVER_ROW_MAPPER, city);
	}

	public int assignDriver(
			String driverId,
			String assignmentId,
			Instant assignedAt,
			Instant completionDueAt) {
		return jdbcTemplate.update("""
				UPDATE drivers
				SET state = 'YELLOW',
				    state_version = state_version + 1,
				    state_changed_at = ?,
				    next_transition_at = ?,
				    active_assignment_id = ?
				WHERE driver_id = ? AND state = 'GREEN' AND active_assignment_id IS NULL
				""",
				timestamp(assignedAt),
				timestamp(completionDueAt),
				assignmentId,
				driverId);
	}

	public int assignDelivery(
			String deliveryId,
			String assignmentId,
			Instant assignedAt,
			String driverId,
			Instant completionDueAt) {
		return jdbcTemplate.update("""
				UPDATE deliveries
				SET status = 'ASSIGNED',
				    assignment_id = ?,
				    assigned_at = ?,
				    assigned_driver_id = ?,
				    completion_due_at = ?
				WHERE delivery_id = ? AND status = 'PENDING'
				""",
				assignmentId,
				timestamp(assignedAt),
				driverId,
				timestamp(completionDueAt),
				deliveryId);
	}

	public int insertDispatch(SimulatorDispatchDocument dispatch) {
		return jdbcTemplate.update("""
				INSERT INTO simulator_dispatch (
				    dispatch_id, order_id, driver_id, completion_due_at, status, attempt_count,
				    next_attempt_at, lease_until, lease_token, created_at, updated_at,
				    dispatched_at, last_error
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""",
				dispatch.id(),
				dispatch.orderId(),
				dispatch.driverId(),
				timestamp(dispatch.completionDueAt()),
				dispatch.status().name(),
				dispatch.attemptCount(),
				timestamp(dispatch.nextAttemptAt()),
				timestamp(dispatch.leaseUntil()),
				dispatch.leaseToken(),
				timestamp(dispatch.createdAt()),
				timestamp(dispatch.updatedAt()),
				timestamp(dispatch.dispatchedAt()),
				dispatch.lastError());
	}

	public SimulatorDispatchDocument claimNextDispatch(Instant now, Instant leaseUntil, String leaseToken) {
		return queryOne("""
				UPDATE simulator_dispatch
				SET status = 'IN_PROGRESS',
				    attempt_count = attempt_count + 1,
				    lease_token = ?,
				    lease_until = ?,
				    updated_at = ?
				WHERE dispatch_id = (
				    SELECT dispatch_id
				    FROM simulator_dispatch
				    WHERE (status = 'PENDING' AND next_attempt_at <= ?)
				       OR (status = 'IN_PROGRESS' AND lease_until <= ?)
				    ORDER BY next_attempt_at ASC NULLS LAST, created_at, dispatch_id
				    LIMIT 1
				    FOR UPDATE SKIP LOCKED
				)
				RETURNING *
				""",
				DISPATCH_ROW_MAPPER,
				leaseToken,
				timestamp(leaseUntil),
				timestamp(now),
				timestamp(now),
				timestamp(now));
	}

	public SimulatorDispatchDocument findDispatchById(String dispatchId) {
		return queryOne(
				"SELECT * FROM simulator_dispatch WHERE dispatch_id = ?",
				DISPATCH_ROW_MAPPER,
				dispatchId);
	}

	public int markDispatchDispatched(SimulatorDispatchDocument dispatch, Instant now) {
		return jdbcTemplate.update("""
				UPDATE simulator_dispatch
				SET status = 'DISPATCHED',
				    dispatched_at = ?,
				    updated_at = ?,
				    lease_until = NULL,
				    lease_token = NULL,
				    next_attempt_at = NULL,
				    last_error = NULL
				WHERE dispatch_id = ? AND status = 'IN_PROGRESS' AND lease_token = ?
				""",
				timestamp(now),
				timestamp(now),
				dispatch.id(),
				dispatch.leaseToken());
	}

	public int recordDispatchFailure(
			SimulatorDispatchDocument dispatch,
			SimulatorDispatchStatus status,
			Instant nextAttemptAt,
			Instant now,
			String reason) {
		return jdbcTemplate.update("""
				UPDATE simulator_dispatch
				SET status = ?,
				    next_attempt_at = ?,
				    updated_at = ?,
				    last_error = ?,
				    lease_until = NULL,
				    lease_token = NULL
				WHERE dispatch_id = ? AND status = 'IN_PROGRESS' AND lease_token = ?
				""",
				status.name(),
				timestamp(nextAttemptAt),
				timestamp(now),
				reason,
				dispatch.id(),
				dispatch.leaseToken());
	}

	public DriverTransitionDocument findTransitionById(String transitionId) {
		return queryOne(
				"SELECT * FROM driver_transitions WHERE transition_id = ?",
				TRANSITION_ROW_MAPPER,
				transitionId);
	}

	public int applyDriverTransition(
			String driverId,
			DriverState expectedCurrentState,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
		return jdbcTemplate.update("""
				UPDATE drivers
				SET state = ?,
				    state_version = state_version + 1,
				    state_changed_at = ?,
				    next_transition_at = ?
				WHERE driver_id = ?
				  AND state = ?
				  AND state_version = ?
				  AND active_assignment_id IS NULL
				""",
				targetState.name(),
				timestamp(occurredAt),
				timestamp(nextTransitionAt),
				driverId,
				expectedCurrentState.name(),
				expectedStateVersion);
	}

	public int insertTransition(DriverTransitionDocument transition) {
		return jdbcTemplate.update("""
				INSERT INTO driver_transitions (
				    transition_id, driver_id, expected_state, expected_state_version,
				    target_state, occurred_at, next_transition_at
				) VALUES (?, ?, ?, ?, ?, ?, ?)
				""",
				transition.transitionId(),
				transition.driverId(),
				transition.expectedState() == null ? null : transition.expectedState().name(),
				transition.expectedStateVersion(),
				transition.targetState().name(),
				timestamp(transition.occurredAt()),
				timestamp(transition.nextTransitionAt()));
	}

	public int scheduleNextTransition(String driverId, long expectedStateVersion, Instant transitionAt) {
		return jdbcTemplate.update("""
				UPDATE drivers
				SET next_transition_at = ?
				WHERE driver_id = ?
				  AND state_version = ?
				  AND state IN ('RED', 'GREEN')
				  AND active_assignment_id IS NULL
				  AND next_transition_at IS NULL
				""",
				timestamp(transitionAt),
				driverId,
				expectedStateVersion);
	}

	public int replaceTransitionDeadline(
			String driverId,
			long expectedStateVersion,
			Instant existingDeadline,
			Instant transitionAt) {
		return jdbcTemplate.update("""
				UPDATE drivers
				SET next_transition_at = ?
				WHERE driver_id = ?
				  AND state_version = ?
				  AND state IN ('RED', 'GREEN')
				  AND active_assignment_id IS NULL
				  AND next_transition_at = ?
				""",
				timestamp(transitionAt),
				driverId,
				expectedStateVersion,
				timestamp(existingDeadline));
	}

	public int releaseDriver(String driverId, String assignmentId, Instant completedAt) {
		return jdbcTemplate.update("""
				UPDATE drivers
				SET state = 'GREEN',
				    state_version = state_version + 1,
				    state_changed_at = ?,
				    next_transition_at = NULL,
				    active_assignment_id = NULL
				WHERE driver_id = ?
				  AND state = 'YELLOW'
				  AND active_assignment_id = ?
				""",
				timestamp(completedAt),
				driverId,
				assignmentId);
	}

	public int completeDelivery(
			String deliveryId,
			String assignmentId,
			String driverId,
			String completionEventId,
			Instant completedAt) {
		return jdbcTemplate.update("""
				UPDATE deliveries
				SET status = 'COMPLETED',
				    completion_event_id = ?,
				    completed_at = ?
				WHERE delivery_id = ?
				  AND status = 'ASSIGNED'
				  AND assignment_id = ?
				  AND assigned_driver_id = ?
				""",
				completionEventId,
				timestamp(completedAt),
				deliveryId,
				assignmentId,
				driverId);
	}

	public int incrementDriverDailyCompletionCount(String driverId, LocalDate completionDate) {
		return jdbcTemplate.update("""
				INSERT INTO driver_daily_completions (driver_id, completion_date, completed_count)
				VALUES (?, ?, 1)
				ON CONFLICT (driver_id, completion_date)
				DO UPDATE SET completed_count = driver_daily_completions.completed_count + 1
				""",
				driverId,
				completionDate);
	}

	public List<DriverDocument> findAllDrivers() {
		return jdbcTemplate.query(
				"SELECT * FROM drivers ORDER BY driver_id",
				DRIVER_ROW_MAPPER);
	}

	public List<DeliveryDocument> findActiveAssignments() {
		return jdbcTemplate.query(
				"SELECT * FROM deliveries WHERE status = 'ASSIGNED' ORDER BY delivery_id",
				DELIVERY_ROW_MAPPER);
	}

	public List<DeliveryActivityRecord> findActiveDeliveries() {
		return jdbcTemplate.query("""
				SELECT order_id, delivery_city, status, requested_at, assigned_at,
				       assigned_driver_id, completed_at
				FROM deliveries
				WHERE status IN ('PENDING', 'ASSIGNED')
				ORDER BY requested_at ASC, order_id ASC
				""",
				DELIVERY_ACTIVITY_ROW_MAPPER);
	}

	public List<DeliveryActivityRecord> findRecentCompletedDeliveries() {
		return jdbcTemplate.query("""
				SELECT order_id, delivery_city, status, requested_at, assigned_at,
				       assigned_driver_id, completed_at
				FROM deliveries
				WHERE status = 'COMPLETED'
				ORDER BY completed_at DESC, order_id ASC
				LIMIT 30
				""",
				DELIVERY_ACTIVITY_ROW_MAPPER);
	}

	public long countDeliveries(DeliveryStatus status) {
		return count("deliveries", "status", status.name());
	}

	public long countDrivers(DriverState state) {
		return count("drivers", "state", state.name());
	}

	public long countDispatches(SimulatorDispatchStatus status) {
		return count("simulator_dispatch", "status", status.name());
	}

	public void seedDriver(
			String driverId,
			String city,
			Instant stateChangedAt,
			Instant nextTransitionAt) {
		jdbcTemplate.update("""
				INSERT INTO drivers (
				    driver_id, city, state, state_version, state_changed_at, next_transition_at
				) VALUES (?, ?, 'RED', 0, ?, ?)
				ON CONFLICT (driver_id) DO NOTHING
				""",
				driverId,
				city,
				timestamp(stateChangedAt),
				timestamp(nextTransitionAt));
	}

	private long count(String table, String column, String value) {
		return jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?",
				Long.class,
				value);
	}

	private <T> T queryOne(String sql, RowMapper<T> rowMapper, Object... args) {
		List<T> results = jdbcTemplate.query(sql, rowMapper, args);
		return results.isEmpty() ? null : results.getFirst();
	}

	private static DeliveryDocument mapDelivery(ResultSet resultSet, int rowNum) throws SQLException {
		return new DeliveryDocument(
				resultSet.getString("delivery_id"),
				resultSet.getString("order_id"),
				resultSet.getString("event_id"),
				resultSet.getString("assignment_id"),
				new DeliveryAddress(
						resultSet.getString("delivery_city"),
						resultSet.getString("delivery_street_name"),
						resultSet.getInt("delivery_house_number")),
				DeliveryStatus.valueOf(resultSet.getString("status")),
				instant(resultSet, "requested_at"),
				instant(resultSet, "assigned_at"),
				resultSet.getString("assigned_driver_id"),
				instant(resultSet, "completion_due_at"),
				resultSet.getString("completion_event_id"),
				instant(resultSet, "completed_at"));
	}

	private static DeliveryActivityRecord mapDeliveryActivity(ResultSet resultSet, int rowNum)
			throws SQLException {
		return new DeliveryActivityRecord(
				resultSet.getString("order_id"),
				resultSet.getString("delivery_city"),
				DeliveryStatus.valueOf(resultSet.getString("status")),
				instant(resultSet, "requested_at"),
				instant(resultSet, "assigned_at"),
				resultSet.getString("assigned_driver_id"),
				instant(resultSet, "completed_at"));
	}

	private static DriverDocument mapDriver(ResultSet resultSet, int rowNum) throws SQLException {
		return new DriverDocument(
				resultSet.getString("driver_id"),
				resultSet.getString("city"),
				DriverState.valueOf(resultSet.getString("state")),
				resultSet.getLong("state_version"),
				instant(resultSet, "state_changed_at"),
				instant(resultSet, "next_transition_at"),
				resultSet.getString("active_assignment_id"));
	}

	private static SimulatorDispatchDocument mapDispatch(ResultSet resultSet, int rowNum) throws SQLException {
		return new SimulatorDispatchDocument(
				resultSet.getString("dispatch_id"),
				resultSet.getString("order_id"),
				resultSet.getString("driver_id"),
				instant(resultSet, "completion_due_at"),
				SimulatorDispatchStatus.valueOf(resultSet.getString("status")),
				resultSet.getInt("attempt_count"),
				instant(resultSet, "next_attempt_at"),
				instant(resultSet, "lease_until"),
				resultSet.getString("lease_token"),
				instant(resultSet, "created_at"),
				instant(resultSet, "updated_at"),
				instant(resultSet, "dispatched_at"),
				resultSet.getString("last_error"));
	}

	private static DriverTransitionDocument mapTransition(ResultSet resultSet, int rowNum) throws SQLException {
		String expectedState = resultSet.getString("expected_state");
		return new DriverTransitionDocument(
				resultSet.getString("transition_id"),
				resultSet.getString("driver_id"),
				expectedState == null ? null : DriverState.valueOf(expectedState),
				resultSet.getLong("expected_state_version"),
				DriverState.valueOf(resultSet.getString("target_state")),
				instant(resultSet, "occurred_at"),
				instant(resultSet, "next_transition_at"));
	}

	private static Instant instant(ResultSet resultSet, String column) throws SQLException {
		Timestamp timestamp = resultSet.getTimestamp(column);
		return timestamp == null ? null : timestamp.toInstant();
	}

	private static Timestamp timestamp(Instant instant) {
		return instant == null ? null : Timestamp.from(instant);
	}
}
