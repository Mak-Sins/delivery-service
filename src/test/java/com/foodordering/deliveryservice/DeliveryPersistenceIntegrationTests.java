package com.foodordering.deliveryservice;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse;
import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse.ActiveDeliverySummary;
import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse.CompletedDeliverySummary;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverSeeder;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;
import com.foodordering.deliveryservice.service.DashboardDeliveryActivityService;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryPersistenceIntegrationTests extends AbstractPostgresIntegrationTest {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private DashboardDeliveryActivityService dashboardDeliveryActivityService;

	@Autowired
	private DriverSeeder driverSeeder;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private MeterRegistry meterRegistry;

	@BeforeEach
	void clearWorkflowData() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
		jdbcTemplate.update("DELETE FROM drivers WHERE driver_id = 'driver-transaction'");
	}

	@Test
	void relationalConstraintsRejectDuplicateDeliveryIdentities() {
		DeliveryTestData.createPendingDelivery(
				repository, "order-1", "event-1", "Beograd", Instant.now());

		assertThatThrownBy(() -> DeliveryTestData.createPendingDelivery(
				repository, "order-1", "event-2", "Beograd", Instant.now()))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> DeliveryTestData.createPendingDelivery(
				repository, "order-2", "event-1", "Beograd", Instant.now()))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void dashboardActivityProjectsActiveDeliveriesAndTheThirtyMostRecentCompletions() {
		Instant base = Instant.parse("2026-01-02T03:04:05Z");
		Instant pendingRequestedAt = base.minusSeconds(20);
		Instant assignedRequestedAt = base.minusSeconds(10);
		Instant assignedAt = base.minusSeconds(5);
		Instant completionDueAt = base.plusSeconds(60);

		DeliveryTestData.createPendingDelivery(
				repository, "order-pending", "event-pending", "Novi Sad", pendingRequestedAt);
		repository.insertDelivery(new DeliveryDocument(
				"delivery-assigned",
				"order-assigned",
				"event-assigned",
				"assignment-assigned",
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.ASSIGNED,
				assignedRequestedAt,
				assignedAt,
				"driver-01",
				completionDueAt,
				null,
				null));

		for (int index = 0; index <= 30; index++) {
			String orderId = switch (index) {
				case 0 -> "order-completed-oldest";
				case 1 -> "order-completed-tie-b";
				case 2 -> "order-completed-tie-a";
				default -> "order-completed-" + index;
			};
			Instant completedAt = base.plusSeconds(index == 1 || index == 2 ? 1 : index);
			repository.insertDelivery(new DeliveryDocument(
					"delivery-completed-" + index,
					orderId,
					"event-completed-" + index,
					"assignment-completed-" + index,
					new DeliveryAddress("Subotica", "Excluded street", 10),
					DeliveryStatus.COMPLETED,
					base.minusSeconds(30),
					base.minusSeconds(10),
					"driver-02",
					completionDueAt,
					"completion-event-" + index,
					completedAt));
		}

		long deliveryCountBeforeQuery = DeliveryTestData.deliveryCount(jdbcTemplate);
		DashboardDeliveryActivityResponse activity = dashboardDeliveryActivityService.getActivity();

		assertThat(activity.activeDeliveries())
				.extracting(ActiveDeliverySummary::orderId)
				.containsExactly("order-pending", "order-assigned");
		ActiveDeliverySummary pending = activity.activeDeliveries().getFirst();
		assertThat(pending.city()).isEqualTo("Novi Sad");
		assertThat(pending.status()).isEqualTo(DeliveryStatus.PENDING);
		assertThat(pending.requestedAt()).isEqualTo(pendingRequestedAt);
		assertThat(pending.assignedAt()).isNull();
		assertThat(pending.assignedDriverId()).isNull();

		ActiveDeliverySummary assigned = activity.activeDeliveries().get(1);
		assertThat(assigned.city()).isEqualTo("Beograd");
		assertThat(assigned.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(assigned.requestedAt()).isEqualTo(assignedRequestedAt);
		assertThat(assigned.assignedAt()).isEqualTo(assignedAt);
		assertThat(assigned.assignedDriverId()).isEqualTo("driver-01");

		List<String> expectedCompletedOrderIds = new ArrayList<>();
		for (int index = 30; index >= 3; index--) {
			expectedCompletedOrderIds.add("order-completed-" + index);
		}
		expectedCompletedOrderIds.add("order-completed-tie-a");
		expectedCompletedOrderIds.add("order-completed-tie-b");
		assertThat(activity.recentCompletedDeliveries())
				.hasSize(30)
				.extracting(CompletedDeliverySummary::orderId)
				.containsExactlyElementsOf(expectedCompletedOrderIds);
		CompletedDeliverySummary newestCompleted = activity.recentCompletedDeliveries().getFirst();
		assertThat(newestCompleted.city()).isEqualTo("Subotica");
		assertThat(newestCompleted.status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(newestCompleted.requestedAt()).isEqualTo(base.minusSeconds(30));
		assertThat(newestCompleted.assignedAt()).isEqualTo(base.minusSeconds(10));
		assertThat(newestCompleted.assignedDriverId()).isEqualTo("driver-02");
		assertThat(newestCompleted.completedAt()).isEqualTo(base.plusSeconds(30));
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(deliveryCountBeforeQuery);
	}

	@Test
	void postgresTransactionRollsBackDriverAndDeliveryWritesTogether() {
		Instant now = Instant.now();
		jdbcTemplate.update("""
				INSERT INTO drivers (driver_id, city, state, state_version, state_changed_at)
				VALUES ('driver-transaction', 'Beograd', 'RED', 0, ?)
				""", java.sql.Timestamp.from(now));

		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
			jdbcTemplate.update("""
					UPDATE drivers
					SET state = 'YELLOW', state_version = 1, active_assignment_id = 'assignment-transaction'
					WHERE driver_id = 'driver-transaction'
					""");
			repository.insertDelivery(new DeliveryDocument(
					"delivery-transaction",
					"order-transaction",
					"event-transaction",
					"assignment-transaction",
					new DeliveryAddress("Beograd", "Teslina", 10),
					DeliveryStatus.ASSIGNED,
					now,
					now,
					"driver-transaction",
					now.plusSeconds(30),
					null,
					null));
			throw new IllegalStateException("rollback transaction");
		})).isInstanceOf(IllegalStateException.class).hasMessage("rollback transaction");

		assertThat(repository.findDriverById("driver-transaction").state()).isEqualTo(DriverState.RED);
		assertThat(repository.findDeliveryByOrderId("order-transaction")).isNull();
	}

	@Test
	void seedsFiveHundredDriversAndPreservesExistingStateAndDeadline() {
		var seededDrivers = repository.findAllDrivers();
		assertThat(seededDrivers).hasSize(500);
		assertThat(seededDrivers)
				.extracting(DriverDocument::id)
				.containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 500)
						.mapToObj(index -> "driver-%02d".formatted(index))
						.toList());
		assertThat(seededDrivers)
				.allSatisfy(driver -> {
					assertThat(driver.state()).isEqualTo(DriverState.RED);
					assertThat(driver.nextTransitionAt()).isAfter(driver.stateChangedAt().plusSeconds(14));
					assertThat(driver.nextTransitionAt()).isBefore(driver.stateChangedAt().plusSeconds(61));
				});
		assertThat(seededDrivers.stream()
				.collect(Collectors.groupingBy(DriverDocument::city, Collectors.counting())))
				.containsExactlyInAnyOrderEntriesOf(Map.of(
						"Beograd", 100L,
						"Novi Sad", 100L,
						"Niš", 100L,
						"Kragujevac", 100L,
						"Subotica", 100L));

		Map<String, String> cityByDriverId = seededDrivers.stream()
				.collect(Collectors.toMap(DriverDocument::id, DriverDocument::city));
		List<String> expectedCities = List.of("Beograd", "Novi Sad", "Niš", "Kragujevac", "Subotica");
		for (int driverNumber = 1; driverNumber <= 20; driverNumber++) {
			assertThat(cityByDriverId.get("driver-%02d".formatted(driverNumber)))
					.isEqualTo(expectedCities.get((driverNumber - 1) / 4));
		}
		for (int cityIndex = 0; cityIndex < expectedCities.size(); cityIndex++) {
			int firstAdditionalDriverNumber = 21 + cityIndex * 36;
			for (int driverNumber = firstAdditionalDriverNumber;
					driverNumber < firstAdditionalDriverNumber + 36;
					driverNumber++) {
				assertThat(cityByDriverId.get("driver-%02d".formatted(driverNumber)))
						.isEqualTo(expectedCities.get(cityIndex));
			}

			int firstExpandedDriverNumber = 201 + cityIndex * 60;
			for (int driverNumber = firstExpandedDriverNumber;
					driverNumber < firstExpandedDriverNumber + 60;
					driverNumber++) {
				assertThat(cityByDriverId.get("driver-%02d".formatted(driverNumber)))
						.isEqualTo(expectedCities.get(cityIndex));
			}
		}

		driverSeeder.run(new DefaultApplicationArguments());
		assertThat(repository.findAllDrivers()).hasSize(500);

		Instant changedAt = Instant.parse("2026-01-02T03:04:05Z");
		Instant existingDeadline = Instant.parse("2026-01-02T03:05:05Z");
		DeliveryTestData.createAssignedDelivery(
				repository,
				"order-seed-preserve",
				"event-seed-preserve",
				"assignment-seed-preserve",
				"driver-01");
		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-01",
				DriverState.YELLOW,
				7,
				changedAt,
				existingDeadline,
				"assignment-seed-preserve");

		driverSeeder.run(new DefaultApplicationArguments());

		DriverDocument preservedDriver = repository.findDriverById("driver-01");
		assertThat(preservedDriver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(preservedDriver.stateVersion()).isEqualTo(7);
		assertThat(preservedDriver.stateChangedAt()).isEqualTo(changedAt);
		assertThat(preservedDriver.nextTransitionAt()).isEqualTo(existingDeadline);
		assertThat(preservedDriver.activeAssignmentId()).isEqualTo("assignment-seed-preserve");
		assertThat(repository.findAllDrivers()).hasSize(500);
	}

	@Test
	void reclaimsExpiredDispatchLeaseAndFencesThePreviousWorker() {
		Instant now = Instant.now();
		DeliveryTestData.createAssignedDelivery(
				repository, "order-expired-lease", "event-expired-lease", "assignment-expired-lease", "driver-01");
		repository.insertDispatch(new SimulatorDispatchDocument(
				"assignment-expired-lease",
				"order-expired-lease",
				"driver-01",
				now.plusSeconds(30),
				SimulatorDispatchStatus.IN_PROGRESS,
				1,
				now.minusSeconds(1),
				now.minusMillis(1),
				"expired-lease-token",
				now.minusSeconds(5),
				now.minusSeconds(1),
				null,
				"HTTP_TIMEOUT"));

		SimulatorDispatchDocument reclaimed = repository.claimNextDispatch(
				now,
				now.plusSeconds(10),
				"reclaimed-lease-token");

		assertThat(reclaimed).isNotNull();
		assertThat(reclaimed.status()).isEqualTo(SimulatorDispatchStatus.IN_PROGRESS);
		assertThat(reclaimed.attemptCount()).isEqualTo(2);
		assertThat(reclaimed.leaseToken()).isEqualTo("reclaimed-lease-token");
		assertThat(repository.markDispatchDispatched(
				new SimulatorDispatchDocument(
						reclaimed.id(),
						reclaimed.orderId(),
						reclaimed.driverId(),
						reclaimed.completionDueAt(),
						reclaimed.status(),
						reclaimed.attemptCount(),
						reclaimed.nextAttemptAt(),
						reclaimed.leaseUntil(),
						"expired-lease-token",
						reclaimed.createdAt(),
						reclaimed.updatedAt(),
						reclaimed.dispatchedAt(),
						reclaimed.lastError()),
				now)).isZero();
		assertThat(repository.markDispatchDispatched(reclaimed, now)).isEqualTo(1);
		assertThat(repository.findDispatchById(reclaimed.id()).status())
				.isEqualTo(SimulatorDispatchStatus.DISPATCHED);
	}

	@Test
	void driverStateMetricsReadCurrentPostgresCounts() {
		assertThat(meterRegistry.get("delivery.driver.state")
				.tag("state", "RED")
				.gauge()
				.value()).isEqualTo(500);

		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-01",
				DriverState.GREEN,
				4,
				Instant.now(),
				null,
				null);

		assertThat(meterRegistry.get("delivery.driver.state")
				.tag("state", "RED")
				.gauge()
				.value()).isEqualTo(499);
		assertThat(meterRegistry.get("delivery.driver.state")
				.tag("state", "GREEN")
				.gauge()
				.value()).isEqualTo(1);
	}
}
