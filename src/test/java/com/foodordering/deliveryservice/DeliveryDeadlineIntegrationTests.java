package com.foodordering.deliveryservice;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.foodordering.deliveryservice.service.DriverTransitionOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionService;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryDeadlineIntegrationTests extends AbstractPostgresIntegrationTest {

	@Autowired
	private DeliveryAssignmentService assignmentService;

	@Autowired
	private DriverTransitionScheduleService scheduleService;

	@Autowired
	private DriverTransitionService transitionService;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@BeforeEach
	void resetDeadlineData() {
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@Test
	void recoversDispatchLeaseAndTransitionReplayAcrossApplicationRestart() {
		Instant requestedAt = Instant.now();
		DeliveryTestData.createPendingDelivery(
				repository, "order-deadline-restart", "event-deadline-restart", "Beograd", requestedAt);
		setDriverGreen("driver-01", 3);
		setDriverGreen("driver-02", 7);

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		Instant transitionOccurredAt = Instant.now();
		assertThat(transitionService.applyTransition(
				"driver-02",
				"transition-restart",
				7,
				DriverState.RED,
				transitionOccurredAt)).isEqualTo(DriverTransitionOutcome.APPLIED);
		Instant transitionDueAt = Instant.now().plusSeconds(120);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 8, transitionDueAt))
				.isEqualTo(DriverTransitionScheduleOutcome.SCHEDULED);

		DeliveryDocument assigned = repository.findDeliveryByOrderId("order-deadline-restart");
		DriverDocument assignedDriver = repository.findDriverById("driver-01");
		SimulatorDispatchDocument initialDispatch = repository.findDispatchById(assigned.assignmentId());
		assertThat(assigned.completionDueAt())
				.isBetween(assigned.assignedAt().plusSeconds(15), assigned.assignedAt().plusSeconds(40));
		assertThat(assignedDriver.nextTransitionAt()).isEqualTo(assigned.completionDueAt());
		assertThat(initialDispatch.status()).isEqualTo(SimulatorDispatchStatus.PENDING);

		Instant beforeRestart = Instant.now();
		SimulatorDispatchDocument expiredLease = repository.claimNextDispatch(
				beforeRestart,
				beforeRestart.minusMillis(1),
				"pre-restart-lease");
		assertThat(expiredLease.id()).isEqualTo(assigned.assignmentId());
		assertThat(expiredLease.attemptCount()).isEqualTo(1);

		try (ConfigurableApplicationContext restartedContext = new SpringApplicationBuilder(DeliveryServiceApplication.class)
				.web(WebApplicationType.NONE)
				.run(
						"--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
						"--spring.datasource.username=" + POSTGRES.getUsername(),
						"--spring.datasource.password=" + POSTGRES.getPassword(),
						"--delivery.dispatch.enabled=false",
						"--spring.rabbitmq.listener.simple.auto-startup=false")) {
			DeliveryJdbcRepository restartedRepository =
					restartedContext.getBean(DeliveryJdbcRepository.class);
			DriverTransitionService restartedTransitionService =
					restartedContext.getBean(DriverTransitionService.class);
			DeliveryDocument reloadedDelivery =
					restartedRepository.findDeliveryByAssignmentId(assigned.assignmentId());
			DriverDocument reloadedAssignedDriver = restartedRepository.findDriverById("driver-01");
			DriverDocument reloadedScheduledDriver = restartedRepository.findDriverById("driver-02");
			SimulatorDispatchDocument reloadedDispatch =
					restartedRepository.findDispatchById(assigned.assignmentId());

			assertThat(reloadedDelivery.completionDueAt()).isEqualTo(assigned.completionDueAt());
			assertThat(reloadedAssignedDriver.nextTransitionAt()).isEqualTo(assigned.completionDueAt());
			assertThat(reloadedDispatch.status()).isEqualTo(SimulatorDispatchStatus.IN_PROGRESS);
			assertThat(reloadedDispatch.attemptCount()).isEqualTo(1);
			assertThat(reloadedDispatch.leaseToken()).isEqualTo("pre-restart-lease");
			assertThat(reloadedScheduledDriver.nextTransitionAt())
					.isEqualTo(transitionDueAt.truncatedTo(ChronoUnit.MILLIS));
			assertThat(reloadedScheduledDriver.state()).isEqualTo(DriverState.RED);
			assertThat(reloadedScheduledDriver.stateVersion()).isEqualTo(8);
			assertThat(restartedTransitionService.applyTransition(
					"driver-02",
					"transition-restart",
					7,
					DriverState.RED,
					transitionOccurredAt)).isEqualTo(DriverTransitionOutcome.IDEMPOTENT_REPLAY);

			SimulatorDispatchDocument recoveredDispatch = restartedRepository.claimNextDispatch(
					Instant.now(),
					Instant.now().plusSeconds(10),
					"post-restart-lease");
			assertThat(recoveredDispatch.id()).isEqualTo(assigned.assignmentId());
			assertThat(recoveredDispatch.attemptCount()).isEqualTo(2);
			assertThat(recoveredDispatch.leaseToken()).isEqualTo("post-restart-lease");
		}
	}

	@Test
	void transitionScheduleIsIdempotentAndCannotBeRerolledForTheSameVersion() {
		setDriverGreen("driver-02", 4);
		Instant scheduledAt = Instant.now().plusSeconds(60);

		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, scheduledAt))
				.isEqualTo(DriverTransitionScheduleOutcome.SCHEDULED);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, scheduledAt))
				.isEqualTo(DriverTransitionScheduleOutcome.IDEMPOTENT_REPLAY);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, scheduledAt.plusSeconds(5)))
				.isEqualTo(DriverTransitionScheduleOutcome.CONFLICTING_SCHEDULE);
		assertThat(repository.findDriverById("driver-02").nextTransitionAt())
				.isEqualTo(scheduledAt.truncatedTo(ChronoUnit.MILLIS));
	}

	@Test
	void elapsedTransitionScheduleCanAdvanceToTheNextPersistedDeadline() {
		setDriverGreen("driver-02", 4);
		Instant elapsedDeadline = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
		Instant nextDeadline = elapsedDeadline.plusSeconds(5);

		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, elapsedDeadline))
				.isEqualTo(DriverTransitionScheduleOutcome.SCHEDULED);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, nextDeadline))
				.isEqualTo(DriverTransitionScheduleOutcome.SCHEDULED);
		assertThat(repository.findDriverById("driver-02").nextTransitionAt())
				.isEqualTo(nextDeadline);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, nextDeadline))
				.isEqualTo(DriverTransitionScheduleOutcome.IDEMPOTENT_REPLAY);
	}

	@Test
	void rejectsStaleAndAssignedDriverTransitionSchedules() {
		setDriverGreen("driver-02", 5);
		Instant scheduledAt = Instant.now().plusSeconds(60);

		assertThat(scheduleService.scheduleNextTransition("driver-02", 4, scheduledAt))
				.isEqualTo(DriverTransitionScheduleOutcome.STALE);

		DeliveryTestData.createAssignedDelivery(
				repository, "order-active-assignment", "event-active-assignment", "active-assignment", "driver-02");
		DeliveryTestData.setDriver(
				jdbcTemplate,
				"driver-02",
				DriverState.YELLOW,
				5,
				Instant.now(),
				null,
				"active-assignment");
		assertThat(scheduleService.scheduleNextTransition("driver-02", 5, scheduledAt))
				.isEqualTo(DriverTransitionScheduleOutcome.REJECTED);
	}

	private void setDriverGreen(String driverId, long stateVersion) {
		DeliveryTestData.setDriver(
				jdbcTemplate,
				driverId,
				DriverState.GREEN,
				stateVersion,
				Instant.now(),
				null,
				null);
	}
}
