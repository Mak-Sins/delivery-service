package com.foodordering.deliveryservice;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryDeadlineIntegrationTests extends AbstractMongoIntegrationTest {

	@Autowired
	private DeliveryAssignmentService assignmentService;

	@Autowired
	private DriverTransitionScheduleService scheduleService;

	@Autowired
	private MongoTemplate mongoTemplate;

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@BeforeEach
	void resetDeadlineData() {
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		Instant now = Instant.now();
		mongoTemplate.updateMulti(
				new Query(),
				new Update()
						.set("state", DriverState.RED)
						.set("stateVersion", 0L)
						.set("stateChangedAt", now)
						.set("nextTransitionAt", now.plusSeconds(30))
						.unset("activeAssignmentId"),
				DriverDocument.class);
	}

	@Test
	void persistsAssignmentAndTransitionDeadlinesAcrossApplicationRestart() {
		Instant requestedAt = Instant.now();
		mongoTemplate.insert(new DeliveryDocument(
				null,
				"order-deadline-restart",
				"event-deadline-restart",
				null,
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.PENDING,
				requestedAt,
				null,
				null,
				null,
				null,
				null));
		setDriverGreen("driver-01", 3);
		setDriverGreen("driver-02", 7);

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();
		Instant transitionDueAt = Instant.now().plusSeconds(120);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 7, transitionDueAt))
				.isEqualTo(DriverTransitionScheduleOutcome.SCHEDULED);

		DeliveryDocument assigned = findDelivery();
		DriverDocument assignedDriver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(assigned.completionDueAt())
				.isBetween(assigned.assignedAt().plusSeconds(15), assigned.assignedAt().plusSeconds(40));
		assertThat(assignedDriver.nextTransitionAt()).isEqualTo(assigned.completionDueAt());

		try (ConfigurableApplicationContext restartedContext = new SpringApplicationBuilder(DeliveryServiceApplication.class)
				.web(WebApplicationType.NONE)
				.run(
						"--delivery.mongodb.uri=" + MONGODB.getReplicaSetUrl(),
						"--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
						"--spring.datasource.username=" + POSTGRES.getUsername(),
						"--spring.datasource.password=" + POSTGRES.getPassword(),
						"--delivery.dispatch.enabled=false",
						"--spring.rabbitmq.listener.simple.auto-startup=false")) {
			MongoTemplate restartedMongoTemplate = restartedContext.getBean(MongoTemplate.class);
			DeliveryDocument reloadedDelivery = restartedMongoTemplate.findById(assigned.id(), DeliveryDocument.class);
			DriverDocument reloadedAssignedDriver =
					restartedMongoTemplate.findById("driver-01", DriverDocument.class);
			DriverDocument reloadedScheduledDriver =
					restartedMongoTemplate.findById("driver-02", DriverDocument.class);

			assertThat(reloadedDelivery.completionDueAt()).isEqualTo(assigned.completionDueAt());
			assertThat(reloadedAssignedDriver.nextTransitionAt()).isEqualTo(assigned.completionDueAt());
			assertThat(reloadedScheduledDriver.nextTransitionAt())
					.isEqualTo(transitionDueAt.truncatedTo(ChronoUnit.MILLIS));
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
		assertThat(mongoTemplate.findById("driver-02", DriverDocument.class).nextTransitionAt())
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
		assertThat(mongoTemplate.findById("driver-02", DriverDocument.class).nextTransitionAt())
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

		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is("driver-02")),
				new Update()
						.set("state", DriverState.YELLOW)
						.set("activeAssignmentId", "active-assignment"),
				DriverDocument.class);
		assertThat(scheduleService.scheduleNextTransition("driver-02", 5, scheduledAt))
				.isEqualTo(DriverTransitionScheduleOutcome.REJECTED);
	}

	private void setDriverGreen(String driverId, long stateVersion) {
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(driverId)),
				new Update()
						.set("state", DriverState.GREEN)
						.set("stateVersion", stateVersion)
						.set("stateChangedAt", Instant.now())
						.unset("nextTransitionAt")
						.unset("activeAssignmentId"),
				DriverDocument.class);
	}

	private DeliveryDocument findDelivery() {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is("order-deadline-restart")),
				DeliveryDocument.class);
	}
}
