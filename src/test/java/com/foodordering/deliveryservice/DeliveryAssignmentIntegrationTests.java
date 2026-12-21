package com.foodordering.deliveryservice;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.rabbitmq.client.Channel;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryAssignmentIntegrationTests extends AbstractPostgresIntegrationTest {

	private static final String ASSIGNMENT_ORDER_ID = "123e4567-e89b-12d3-a456-426614174010";

	@Autowired
	private DeliveryAssignmentService assignmentService;

	@Autowired
	private DeliveryRequestedListener listener;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private MeterRegistry meterRegistry;

	@BeforeEach
	void clearDeliveries() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@AfterEach
	void restoreSeededDrivers() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@Test
	void leavesDeliveryPendingWhenOnlyAnotherCityHasGreenDrivers() {
		DeliveryTestData.createPendingDelivery(repository, "order-city-match", "event-city-match", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		setDriverGreen("driver-05", 4);
		long noAvailableBefore = timerCount("driver.selection.duration", "no_available_driver");
		long assignmentNoAvailableBefore = timerCount("delivery.assignment.duration", "no_available_driver");

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();
		assertThat(timerCount("driver.selection.duration", "no_available_driver"))
				.isEqualTo(noAvailableBefore + 1);
		assertThat(timerCount("delivery.assignment.duration", "no_available_driver"))
				.isEqualTo(assignmentNoAvailableBefore + 1);

		DeliveryDocument delivery = repository.findDeliveryByOrderId("order-city-match");
		assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING);
		DriverDocument unrelatedCityDriver = repository.findDriverById("driver-05");
		assertThat(unrelatedCityDriver.state()).isEqualTo(DriverState.GREEN);
		assertThat(unrelatedCityDriver.activeAssignmentId()).isNull();
	}

	@Test
	void recordsAssignmentOutcomesForNoPendingWorkAndSuccessfulAssignment() {
		long noPendingBefore = timerCount("delivery.assignment.duration", "no_pending_delivery");
		long selectedBefore = timerCount("driver.selection.duration", "selected");
		long assignedBefore = timerCount("delivery.assignment.duration", "assigned");
		long waitingBefore = timerCount("delivery.waiting.time");

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();
		assertThat(timerCount("delivery.assignment.duration", "no_pending_delivery"))
				.isEqualTo(noPendingBefore + 1);
		assertThat(timerCount("driver.selection.duration", "selected")).isEqualTo(selectedBefore);

		DeliveryTestData.createPendingDelivery(
				repository, "order-timed-assignment", "event-timed-assignment", "Beograd", Instant.now());
		setDriverGreen("driver-01", 0);

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		assertThat(timerCount("driver.selection.duration", "selected")).isEqualTo(selectedBefore + 1);
		assertThat(timerCount("delivery.assignment.duration", "assigned")).isEqualTo(assignedBefore + 1);
		assertThat(timerCount("delivery.waiting.time")).isEqualTo(waitingBefore + 1);
	}

	@Test
	void recordsOnlyFixedAssignmentQueryOperationsWithBoundedLabels() {
		DeliveryTestData.createPendingDelivery(
				repository, "order-query-metrics", "event-query-metrics", "Beograd", Instant.now());
		setDriverGreen("driver-01", 0);
		long findPendingBefore = dbQueryTimerCount("find_pending_delivery", "success");
		long findAvailableBefore = dbQueryTimerCount("find_available_driver", "success");
		long assignDriverBefore = dbQueryTimerCount("assign_driver", "success");
		long assignDeliveryBefore = dbQueryTimerCount("assign_delivery", "success");
		long insertDispatchBefore = dbQueryTimerCount("insert_dispatch", "success");

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();

		assertThat(dbQueryTimerCount("find_pending_delivery", "success"))
				.isEqualTo(findPendingBefore + 1);
		assertThat(dbQueryTimerCount("find_available_driver", "success"))
				.isEqualTo(findAvailableBefore + 1);
		assertThat(dbQueryTimerCount("assign_driver", "success")).isEqualTo(assignDriverBefore + 1);
		assertThat(dbQueryTimerCount("assign_delivery", "success")).isEqualTo(assignDeliveryBefore + 1);
		assertThat(dbQueryTimerCount("insert_dispatch", "success")).isEqualTo(insertDispatchBefore + 1);

		assertThat(meterRegistry.find("db.query.duration").meters().stream()
				.map(meter -> meter.getId().getTag("operation"))
				.distinct()
				.toList())
				.containsExactlyInAnyOrder(
						"find_pending_delivery",
						"find_available_driver",
						"assign_driver",
						"assign_delivery",
						"insert_dispatch");
		assertThat(meterRegistry.find("db.query.duration").meters())
				.allSatisfy(meter -> {
					assertThat(meter.getId().getTags())
							.extracting(Tag::getKey)
							.containsExactlyInAnyOrder("operation", "outcome");
					assertThat(meter.getId().getTag("outcome")).isIn("success", "error");
				});
	}

	@Test
	void recordsOneAssignmentDurationAcrossTransientRetries() {
		DeliveryTestData.createPendingDelivery(
				repository, "order-retried-assignment", "event-retried-assignment", "Beograd", Instant.now());
		setDriverGreen("driver-01", 0);
		long selectedBefore = timerCount("driver.selection.duration", "selected");
		long assignedBefore = timerCount("delivery.assignment.duration", "assigned");

		try {
			createTransientDriverUpdateFailure();
			assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		} finally {
			dropTransientDriverUpdateFailure();
		}

		assertThat(timerCount("driver.selection.duration", "selected")).isEqualTo(selectedBefore + 2);
		assertThat(timerCount("delivery.assignment.duration", "assigned")).isEqualTo(assignedBefore + 1);
	}

	@Test
	void assignsOldestPendingDeliveryWhenMatchingDriverBecomesGreen() {
		DeliveryTestData.createPendingDelivery(repository, "order-oldest", "event-oldest", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		DeliveryTestData.createPendingDelivery(repository, "order-newer", "event-newer", "Beograd",
				Instant.parse("2026-12-08T10:01:00Z"));

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();
		assertThat(repository.findDeliveryByOrderId("order-oldest").status()).isEqualTo(DeliveryStatus.PENDING);
		assertThat(repository.findDeliveryByOrderId("order-newer").status()).isEqualTo(DeliveryStatus.PENDING);

		setDriverGreen("driver-01", 7);
		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();

		DeliveryDocument oldest = repository.findDeliveryByOrderId("order-oldest");
		DeliveryDocument newer = repository.findDeliveryByOrderId("order-newer");
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(oldest.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(oldest.assignedDriverId()).isEqualTo("driver-01");
		assertThat(oldest.assignmentId()).isNotBlank();
		assertThat(newer.status()).isEqualTo(DeliveryStatus.PENDING);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(8);
		assertThat(driver.activeAssignmentId()).isEqualTo(oldest.assignmentId());
	}

	@Test
	void choosesDriverWithFewestCompletionsForCurrentBusinessDate() {
		Instant requestedAt = Instant.now();
		DeliveryTestData.createPendingDelivery(
				repository, "order-fair-count", "event-fair-count", "Beograd", requestedAt);

		setDriverGreen("driver-01", 7);
		setDriverGreen("driver-02", 8);
		setDriverGreen("driver-03", 9);
		setDriverGreen("driver-04", 10);
		setDriverGreen("driver-05", 11);
		insertDailyCompletionCount("driver-01", businessDate(), 2);
		insertDailyCompletionCount("driver-02", businessDate(), 1);
		insertDailyCompletionCount("driver-03", businessDate().minusDays(1), 8);

		DeliveryTestData.createAssignedDelivery(
				repository, "order-busy-driver", "event-busy-driver", "assignment-busy-driver", "driver-04");
		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-04",
				DriverState.YELLOW,
				11,
				Instant.now(),
				Instant.now().plusSeconds(30),
				"assignment-busy-driver");

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();

		assertThat(repository.findDeliveryByOrderId("order-fair-count").assignedDriverId())
				.isEqualTo("driver-03");
		assertThat(repository.findDeliveryByOrderId("order-busy-driver").status())
				.isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(repository.findDriverById("driver-05").state()).isEqualTo(DriverState.GREEN);
	}

	@Test
	void breaksEqualCompletionCountsByGreenDurationThenDriverId() {
		Instant requestedAt = Instant.now();
		DeliveryTestData.createPendingDelivery(
				repository, "order-fair-tie-1", "event-fair-tie-1", "Beograd", requestedAt);
		DeliveryTestData.createPendingDelivery(
				repository, "order-fair-tie-2", "event-fair-tie-2", "Beograd", requestedAt.plusSeconds(1));
		DeliveryTestData.createPendingDelivery(
				repository, "order-fair-tie-3", "event-fair-tie-3", "Beograd", requestedAt.plusSeconds(2));

		Instant oldestAvailability = Instant.now().minusSeconds(7200);
		Instant tiedAvailability = Instant.now().minusSeconds(3600);
		setDriverGreenAt("driver-01", 7, tiedAvailability);
		setDriverGreenAt("driver-02", 8, tiedAvailability);
		setDriverGreenAt("driver-03", 9, oldestAvailability);
		setDriverGreenAt("driver-04", 10, tiedAvailability);
		for (String driverId : List.of("driver-01", "driver-02", "driver-03", "driver-04")) {
			insertDailyCompletionCount(driverId, businessDate(), 1);
		}

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		assertThat(repository.findDeliveryByOrderId("order-fair-tie-1").assignedDriverId())
				.isEqualTo("driver-03");
		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		assertThat(repository.findDeliveryByOrderId("order-fair-tie-2").assignedDriverId())
				.isEqualTo("driver-01");
		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		assertThat(repository.findDeliveryByOrderId("order-fair-tie-3").assignedDriverId())
				.isEqualTo("driver-02");
	}

	@Test
	void assignsAnIncomingRequestBeforeAcknowledgingIt() throws Exception {
		setDriverGreen("driver-01", 2);
		Channel channel = mock(Channel.class);
		doAnswer(invocation -> {
			DeliveryDocument delivery = repository.findDeliveryByOrderId(ASSIGNMENT_ORDER_ID);
			DriverDocument driver = repository.findDriverById("driver-01");
			assertThat(delivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
			assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
			assertThat(driver.activeAssignmentId()).isEqualTo(delivery.assignmentId());
			return null;
		}).when(channel).basicAck(72L, false);

		listener.receive(deliveryRequestMessage(72L), channel);

		verify(channel).basicAck(72L, false);
	}

	@Test
	void concurrentClaimsCannotAssignOneDriverToTwoDeliveries() throws Exception {
		DeliveryTestData.createPendingDelivery(repository, "order-concurrent-1", "event-concurrent-1", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		DeliveryTestData.createPendingDelivery(repository, "order-concurrent-2", "event-concurrent-2", "Beograd",
				Instant.parse("2026-12-08T10:01:00Z"));
		setDriverGreen("driver-01", 0);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		Future<Boolean> first = executor.submit(() -> assignWhenReleased(ready, start));
		Future<Boolean> second = executor.submit(() -> assignWhenReleased(ready, start));
		try {
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();

			boolean firstAssigned = first.get(30, TimeUnit.SECONDS);
			boolean secondAssigned = second.get(30, TimeUnit.SECONDS);
			assertThat(List.of(firstAssigned, secondAssigned).stream().filter(Boolean::booleanValue).count())
					.isEqualTo(1);
		} finally {
			start.countDown();
			executor.shutdownNow();
			assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
		}

		List<DeliveryDocument> assigned = repository.findActiveAssignments();
		assertThat(assigned).hasSize(1);
		assertThat(assigned.get(0).assignedDriverId()).isEqualTo("driver-01");
		assertThat(List.of(
				repository.findDeliveryByOrderId("order-concurrent-1"),
				repository.findDeliveryByOrderId("order-concurrent-2")))
				.anySatisfy(delivery -> assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING));
		assertThat(List.of(
				repository.findDeliveryByOrderId("order-concurrent-1"),
				repository.findDeliveryByOrderId("order-concurrent-2")))
				.anySatisfy(delivery -> assertThat(delivery.status()).isEqualTo(DeliveryStatus.ASSIGNED));

		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.activeAssignmentId()).isEqualTo(assigned.get(0).assignmentId());
	}

	@Test
	void rollsBackDriverAndDeliveryWhenDispatchInsertFails() {
		DeliveryTestData.createPendingDelivery(
				repository, "order-rollback", "event-rollback", "Beograd", Instant.now());
		setDriverGreen("driver-01", 0);
		long assignmentErrorBefore = timerCount("delivery.assignment.duration", "error");
		long insertDispatchErrorBefore = dbQueryTimerCount("insert_dispatch", "error");
		jdbcTemplate.execute("""
				CREATE OR REPLACE FUNCTION fail_simulator_dispatch_insert()
				RETURNS trigger AS $function$
				BEGIN
				    RAISE EXCEPTION 'injected dispatch insert failure';
				END;
				$function$ LANGUAGE plpgsql
				""");
		jdbcTemplate.execute("""
				CREATE TRIGGER fail_simulator_dispatch_insert
				BEFORE INSERT ON simulator_dispatch
				FOR EACH ROW EXECUTE FUNCTION fail_simulator_dispatch_insert()
				""");

		try {
			assertThatThrownBy(() -> assignmentService.assignNextPendingDelivery("Beograd"))
					.isInstanceOf(DataAccessException.class);
		} finally {
			jdbcTemplate.execute("DROP TRIGGER IF EXISTS fail_simulator_dispatch_insert ON simulator_dispatch");
			jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_simulator_dispatch_insert()");
		}
		assertThat(timerCount("delivery.assignment.duration", "error"))
				.isEqualTo(assignmentErrorBefore + 1);
		assertThat(dbQueryTimerCount("insert_dispatch", "error"))
				.isEqualTo(insertDispatchErrorBefore + 1);

		assertThat(repository.findDeliveryByOrderId("order-rollback").status())
				.isEqualTo(DeliveryStatus.PENDING);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.GREEN);
		assertThat(driver.activeAssignmentId()).isNull();
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM simulator_dispatch", Long.class)).isZero();
	}

	private void createTransientDriverUpdateFailure() {
		jdbcTemplate.execute("CREATE SEQUENCE assignment_retry_counter START WITH 1");
		jdbcTemplate.execute("""
				CREATE FUNCTION fail_first_driver_assignment()
				RETURNS trigger AS $function$
				BEGIN
				    IF nextval('assignment_retry_counter') = 1 THEN
				        RAISE EXCEPTION 'injected serialization failure' USING ERRCODE = '40001';
				    END IF;
				    RETURN NEW;
				END;
				$function$ LANGUAGE plpgsql
				""");
		jdbcTemplate.execute("""
				CREATE TRIGGER fail_first_driver_assignment
				BEFORE UPDATE ON drivers
				FOR EACH ROW EXECUTE FUNCTION fail_first_driver_assignment()
				""");
	}

	private void dropTransientDriverUpdateFailure() {
		jdbcTemplate.execute("DROP TRIGGER IF EXISTS fail_first_driver_assignment ON drivers");
		jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_first_driver_assignment()");
		jdbcTemplate.execute("DROP SEQUENCE IF EXISTS assignment_retry_counter");
	}

	private boolean assignWhenReleased(CountDownLatch ready, CountDownLatch start) throws InterruptedException {
		ready.countDown();
		if (!start.await(10, TimeUnit.SECONDS)) {
			throw new IllegalStateException("Timed out waiting to start concurrent assignment.");
		}
		return assignmentService.assignNextPendingDelivery("Beograd");
	}

	private void setDriverGreen(String driverId, long stateVersion) {
		setDriverGreenAt(driverId, stateVersion, Instant.parse("2026-12-08T09:00:00Z"));
	}

	private void setDriverGreenAt(String driverId, long stateVersion, Instant stateChangedAt) {
		DeliveryTestData.setDriver(
				jdbcTemplate,
				driverId,
				DriverState.GREEN,
				stateVersion,
				stateChangedAt,
				stateChangedAt.plusSeconds(60),
				null);
	}

	private void insertDailyCompletionCount(String driverId, LocalDate completionDate, long count) {
		jdbcTemplate.update("""
				INSERT INTO driver_daily_completions (driver_id, completion_date, completed_count)
				VALUES (?, ?, ?)
				""",
				driverId,
				completionDate,
				count);
	}

	private static LocalDate businessDate() {
		return LocalDate.now(ZoneId.of("Europe/Belgrade"));
	}

	private static Message deliveryRequestMessage(long deliveryTag) {
		String body = """
				{
				  "eventVersion": 1,
				  "eventId": "123e4567-e89b-12d3-a456-426614174011",
				  "eventType": "DeliveryRequested",
				  "orderId": "%s",
				  "requestedAt": "2026-12-08T10:00:00Z",
				  "deliveryAddress": {
				    "city": "Beograd",
				    "streetName": "Teslina",
				    "houseNumber": 10
				  }
				}
				""".formatted(ASSIGNMENT_ORDER_ID);
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(deliveryTag);
		return new Message(body.getBytes(java.nio.charset.StandardCharsets.UTF_8), properties);
	}

	private long timerCount(String name, String outcome) {
		return Timer.builder(name)
				.tag("outcome", outcome)
				.register(meterRegistry)
				.count();
	}

	private long timerCount(String name) {
		return Timer.builder(name)
				.register(meterRegistry)
				.count();
	}

	private long dbQueryTimerCount(String operation, String outcome) {
		return Timer.builder("db.query.duration")
				.tag("operation", operation)
				.tag("outcome", outcome)
				.register(meterRegistry)
				.count();
	}
}
