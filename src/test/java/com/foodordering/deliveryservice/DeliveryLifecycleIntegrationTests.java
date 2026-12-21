package com.foodordering.deliveryservice;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.DriverTransitionDocument;
import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.service.DeliveryCompletionOutcome;
import com.foodordering.deliveryservice.service.DeliveryCompletionService;
import com.foodordering.deliveryservice.service.DriverTransitionOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionService;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryLifecycleIntegrationTests extends AbstractPostgresIntegrationTest {

	@Autowired
	private DriverTransitionService driverTransitionService;

	@Autowired
	private DeliveryCompletionService deliveryCompletionService;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private MeterRegistry meterRegistry;

	@Autowired
	private DeliveryMetrics deliveryMetrics;

	@BeforeEach
	void clearLifecycleData() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@AfterEach
	void restoreSeededDrivers() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@Test
	void appliesVersionedTransitionAndDeduplicatesItsStableId() {
		Instant occurredAt = Instant.parse("2026-12-08T10:00:00Z");
		createPendingDelivery("order-transition", "event-transition", occurredAt);
		setDriver("driver-01", DriverState.RED, 4, null);

		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"driver-01",
				"transition-01",
				4,
				DriverState.GREEN,
				occurredAt);

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.APPLIED);
		DriverTransitionDocument transition = repository.findTransitionById("transition-01");
		assertThat(transition).isNotNull();
		assertThat(transition.expectedStateVersion()).isEqualTo(4);
		assertThat(transition.targetState()).isEqualTo(DriverState.GREEN);
		assertThat(transition.occurredAt()).isEqualTo(occurredAt);

		DeliveryDocument delivery = findDelivery("order-transition");
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(delivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(delivery.assignedDriverId()).isEqualTo("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(6);

		assertThat(driverTransitionService.applyTransition(
				"driver-01",
				"transition-01",
				4,
				DriverState.GREEN,
				occurredAt)).isEqualTo(DriverTransitionOutcome.IDEMPOTENT_REPLAY);
		assertThat(driverTransitionService.applyTransition(
				"driver-01",
				"transition-01",
				4,
				DriverState.RED,
				occurredAt)).isEqualTo(DriverTransitionOutcome.CONFLICTING_REPLAY);
		assertThat(repository.findDriverById("driver-01").stateVersion()).isEqualTo(6);
	}

	@Test
	void rejectsYellowToRedWithoutChangingActiveAssignment() {
		DeliveryTestData.createAssignedDelivery(
				repository, "order-yellow-red", "event-yellow-red", "assignment-active", "driver-01");
		setDriver("driver-01", DriverState.YELLOW, 8, "assignment-active");

		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"driver-01",
				"transition-yellow-red",
				8,
				DriverState.RED,
				Instant.parse("2026-12-08T10:00:00Z"));

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.REJECTED);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(8);
		assertThat(driver.activeAssignmentId()).isEqualTo("assignment-active");
		assertThat(repository.findTransitionById("transition-yellow-red")).isNull();
	}

	@Test
	void rejectsStaleDriverTransitionWithoutOverwritingCurrentState() {
		setDriver("driver-01", DriverState.RED, 5, null);

		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"driver-01",
				"transition-stale",
				4,
				DriverState.GREEN,
				Instant.parse("2026-12-08T10:00:00Z"));

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.STALE);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.RED);
		assertThat(driver.stateVersion()).isEqualTo(5);
		assertThat(repository.findTransitionById("transition-stale")).isNull();
	}

	@Test
	void acceptsGreenToRedTransitionWhenNoAssignmentIsActive() {
		setDriver("driver-01", DriverState.GREEN, 5, null);

		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"driver-01",
				"transition-green-red",
				5,
				DriverState.RED,
				Instant.parse("2026-12-08T10:00:00Z"));

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.APPLIED);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.RED);
		assertThat(driver.stateVersion()).isEqualTo(6);
		assertThat(driver.activeAssignmentId()).isNull();
		assertThat(driver.nextTransitionAt()).isNull();
	}

	@Test
	void reportsUnknownDriverWithoutCreatingTransition() {
		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"unknown-driver",
				"transition-unknown",
				0,
				DriverState.GREEN,
				Instant.parse("2026-12-08T10:00:00Z"));

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.UNKNOWN_DRIVER);
		assertThat(repository.findTransitionById("transition-unknown")).isNull();
	}

	@Test
	void completesActiveAssignmentAndHandlesDuplicateCompletionIdempotently() {
		createAssignedDelivery("order-completion", "event-completion", "assignment-completion", "driver-01");
		createPendingDelivery(
				"order-pending-after-completion",
				"event-pending-after-completion",
				Instant.parse("2026-12-08T09:00:00Z"));
		setDriver("driver-01", DriverState.YELLOW, 11, "assignment-completion");
		Instant completedAt = Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
		double completedBefore = completedDeliveryCount();
		long durationBefore = timerCount("delivery.duration");

		assertThat(deliveryCompletionService.complete(
				"assignment-completion",
				"completion-event",
				completedAt))
				.isEqualTo(DeliveryCompletionOutcome.COMPLETED);
		assertThat(completedDeliveryCount()).isEqualTo(completedBefore + 1);
		assertThat(timerCount("delivery.duration")).isEqualTo(durationBefore + 1);

		DeliveryDocument completed = findDelivery("order-completion");
		DeliveryDocument nextDelivery = findDelivery("order-pending-after-completion");
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(completed.status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(nextDelivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(13);
		assertThat(driver.activeAssignmentId()).isEqualTo(nextDelivery.assignmentId());
		assertThat(dailyCompletionCount("driver-01", completedAt)).isEqualTo(1);

		assertThat(deliveryCompletionService.complete(
				"assignment-completion",
				"completion-event",
				completedAt))
				.isEqualTo(DeliveryCompletionOutcome.ALREADY_COMPLETED);
		assertThat(completedDeliveryCount()).isEqualTo(completedBefore + 1);
		assertThat(timerCount("delivery.duration")).isEqualTo(durationBefore + 1);
		assertThat(deliveryCompletionService.complete(
				"assignment-completion",
				"conflicting-completion-event",
				completedAt.plusMillis(1)))
				.isEqualTo(DeliveryCompletionOutcome.CONFLICTING_REPLAY);
		assertThat(completedDeliveryCount()).isEqualTo(completedBefore + 1);
		assertThat(timerCount("delivery.duration")).isEqualTo(durationBefore + 1);
		assertThat(findDelivery("order-completion").status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(repository.findDriverById("driver-01").activeAssignmentId())
				.isEqualTo(nextDelivery.assignmentId());
		assertThat(dailyCompletionCount("driver-01", completedAt)).isEqualTo(1);
	}

	@Test
	void rejectsNegativeLifecycleDurations() {
		long durationBefore = timerCount("delivery.duration");
		long waitingBefore = timerCount("delivery.waiting.time");

		deliveryMetrics.recordDeliveryDuration(java.time.Duration.ofSeconds(-1));
		deliveryMetrics.recordWaitingTime(java.time.Duration.ofSeconds(-1));

		assertThat(timerCount("delivery.duration")).isEqualTo(durationBefore);
		assertThat(timerCount("delivery.waiting.time")).isEqualTo(waitingBefore);
	}

	@Test
	void completionCountAffectsTheNextFairAssignment() {
		createAssignedDelivery(
				"order-fair-completion",
				"event-fair-completion",
				"assignment-fair-completion",
				"driver-01");
		Instant completedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		LocalDate businessDate = completedAt.atZone(ZoneId.of("Europe/Belgrade")).toLocalDate();
		createPendingDelivery(
				"order-next-fair-assignment",
				"event-next-fair-assignment",
				completedAt.minusSeconds(30));
		setDriver("driver-01", DriverState.YELLOW, 11, "assignment-fair-completion");
		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-02",
				DriverState.GREEN,
				7,
				completedAt.minusSeconds(1200),
				null,
				null);
		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-03",
				DriverState.GREEN,
				7,
				completedAt.minusSeconds(3600),
				null,
				null);
		jdbcTemplate.update("""
				INSERT INTO driver_daily_completions (driver_id, completion_date, completed_count)
				VALUES ('driver-03', ?, 1)
				""",
				businessDate);

		assertThat(deliveryCompletionService.complete(
				"assignment-fair-completion",
				"completion-event-fair",
				completedAt))
				.isEqualTo(DeliveryCompletionOutcome.COMPLETED);

		DeliveryDocument completed = findDelivery("order-fair-completion");
		DeliveryDocument nextDelivery = findDelivery("order-next-fair-assignment");
		assertThat(completed.status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(dailyCompletionCount("driver-01", completedAt)).isEqualTo(1);
		assertThat(nextDelivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(nextDelivery.assignedDriverId()).isEqualTo("driver-02");
		assertThat(repository.findDriverById("driver-02").activeAssignmentId())
				.isEqualTo(nextDelivery.assignmentId());
	}

	@Test
	void rollsBackDeliveryDriverAndDailyCountWhenAggregateWriteFails() {
		createAssignedDelivery("order-rollback", "event-rollback", "assignment-rollback", "driver-01");
		setDriver("driver-01", DriverState.YELLOW, 11, "assignment-rollback");
		Instant completedAt = Instant.parse("2026-12-15T23:30:00Z");

		try {
			jdbcTemplate.execute("""
					CREATE FUNCTION reject_daily_completion_write() RETURNS trigger
					LANGUAGE plpgsql
					AS $$
					BEGIN
					    RAISE EXCEPTION 'forced daily completion write failure';
					END;
					$$
					""");
			jdbcTemplate.execute("""
					CREATE TRIGGER reject_daily_completion_write
					BEFORE INSERT OR UPDATE ON driver_daily_completions
					FOR EACH ROW EXECUTE FUNCTION reject_daily_completion_write()
					""");

			assertThatThrownBy(() -> deliveryCompletionService.complete(
					"assignment-rollback",
					"completion-event-rollback",
					completedAt))
					.isInstanceOf(DataAccessException.class);

			assertThat(findDelivery("order-rollback").status()).isEqualTo(DeliveryStatus.ASSIGNED);
			DriverDocument driver = repository.findDriverById("driver-01");
			assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
			assertThat(driver.activeAssignmentId()).isEqualTo("assignment-rollback");
			assertThat(dailyCompletionCount("driver-01", completedAt)).isZero();
		} finally {
			jdbcTemplate.execute(
					"DROP TRIGGER IF EXISTS reject_daily_completion_write ON driver_daily_completions");
			jdbcTemplate.execute("DROP FUNCTION IF EXISTS reject_daily_completion_write()");
		}
	}

	@Test
	void ignoresUnknownCompletionCallbackWithoutChangingDriver() {
		DeliveryTestData.createAssignedDelivery(
				repository, "order-unknown-callback", "event-unknown-callback", "assignment-active", "driver-01");
		setDriver("driver-01", DriverState.YELLOW, 9, "assignment-active");

		assertThat(deliveryCompletionService.complete("assignment-unknown"))
				.isEqualTo(DeliveryCompletionOutcome.UNKNOWN_ASSIGNMENT);

		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(9);
		assertThat(driver.activeAssignmentId()).isEqualTo("assignment-active");
	}

	@Test
	void ignoresCompletionWhenDriverDoesNotOwnTheAssignment() {
		createAssignedDelivery("order-mismatched", "event-mismatched", "assignment-mismatched", "driver-01");
		createAssignedDelivery("order-other-active", "event-other-active", "different-assignment", "driver-01");
		setDriver("driver-01", DriverState.YELLOW, 9, "different-assignment");
		double completedBefore = completedDeliveryCount();

		assertThat(deliveryCompletionService.complete("assignment-mismatched"))
				.isEqualTo(DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH);
		assertThat(completedDeliveryCount()).isEqualTo(completedBefore);

		assertThat(findDelivery("order-mismatched").status()).isEqualTo(DeliveryStatus.ASSIGNED);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(9);
		assertThat(driver.activeAssignmentId()).isEqualTo("different-assignment");
	}

	private void createPendingDelivery(String orderId, String eventId, Instant requestedAt) {
		DeliveryTestData.createPendingDelivery(repository, orderId, eventId, "Beograd", requestedAt);
	}

	private void createAssignedDelivery(String orderId, String eventId, String assignmentId, String driverId) {
		DeliveryTestData.createAssignedDelivery(repository, orderId, eventId, assignmentId, driverId);
	}

	private DeliveryDocument findDelivery(String orderId) {
		return repository.findDeliveryByOrderId(orderId);
	}

	private void setDriver(String driverId, DriverState state, long stateVersion, String activeAssignmentId) {
		DeliveryTestData.setDriver(
				jdbcTemplate,
				driverId,
				state,
				stateVersion,
				Instant.parse("2026-12-08T08:00:00Z"),
				null,
				activeAssignmentId);
	}

	private long dailyCompletionCount(String driverId, Instant completedAt) {
		LocalDate completionDate = completedAt.atZone(ZoneId.of("Europe/Belgrade")).toLocalDate();
		return jdbcTemplate.queryForObject("""
				SELECT COALESCE(MAX(completed_count), 0)::bigint
				FROM driver_daily_completions
				WHERE driver_id = ? AND completion_date = ?
				""",
				Long.class,
				driverId,
				completionDate);
	}

	private double completedDeliveryCount() {
		return Counter.builder("deliveries.completed")
				.register(meterRegistry)
				.count();
	}

	private long timerCount(String name) {
		return Timer.builder(name)
				.register(meterRegistry)
				.count();
	}
}
