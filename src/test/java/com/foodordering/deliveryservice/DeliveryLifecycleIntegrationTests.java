package com.foodordering.deliveryservice;

import java.time.Instant;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.DriverTransitionDocument;
import com.foodordering.deliveryservice.service.DeliveryCompletionOutcome;
import com.foodordering.deliveryservice.service.DeliveryCompletionService;
import com.foodordering.deliveryservice.service.DriverTransitionOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
class DeliveryLifecycleIntegrationTests extends AbstractMongoIntegrationTest {

	@Autowired
	private DriverTransitionService driverTransitionService;

	@Autowired
	private DeliveryCompletionService deliveryCompletionService;

	@Autowired
	private MongoTemplate mongoTemplate;

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@BeforeEach
	void clearLifecycleData() {
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		mongoTemplate.remove(new Query(), DriverTransitionDocument.class);
		resetDrivers();
	}

	@AfterEach
	void restoreSeededDrivers() {
		resetDrivers();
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
		DriverTransitionDocument transition = mongoTemplate.findById(
				"transition-01",
				DriverTransitionDocument.class);
		assertThat(transition).isNotNull();
		assertThat(transition.expectedStateVersion()).isEqualTo(4);
		assertThat(transition.targetState()).isEqualTo(DriverState.GREEN);
		assertThat(transition.occurredAt()).isEqualTo(occurredAt);

		DeliveryDocument delivery = findDelivery("order-transition");
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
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
		assertThat(mongoTemplate.findById("driver-01", DriverDocument.class).stateVersion()).isEqualTo(6);
	}

	@Test
	void rejectsYellowToRedWithoutChangingActiveAssignment() {
		setDriver("driver-01", DriverState.YELLOW, 8, "assignment-active");

		DriverTransitionOutcome outcome = driverTransitionService.applyTransition(
				"driver-01",
				"transition-yellow-red",
				8,
				DriverState.RED,
				Instant.parse("2026-12-08T10:00:00Z"));

		assertThat(outcome).isEqualTo(DriverTransitionOutcome.REJECTED);
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(8);
		assertThat(driver.activeAssignmentId()).isEqualTo("assignment-active");
		assertThat(mongoTemplate.findById("transition-yellow-red", DriverTransitionDocument.class)).isNull();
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
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.RED);
		assertThat(driver.stateVersion()).isEqualTo(5);
		assertThat(mongoTemplate.findById("transition-stale", DriverTransitionDocument.class)).isNull();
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
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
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
		assertThat(mongoTemplate.findById("transition-unknown", DriverTransitionDocument.class)).isNull();
	}

	@Test
	void completesActiveAssignmentAndHandlesDuplicateCompletionIdempotently() {
		createAssignedDelivery("order-completion", "event-completion", "assignment-completion", "driver-01");
		createPendingDelivery(
				"order-pending-after-completion",
				"event-pending-after-completion",
				Instant.parse("2026-12-08T09:00:00Z"));
		setDriver("driver-01", DriverState.YELLOW, 11, "assignment-completion");

		assertThat(deliveryCompletionService.complete("assignment-completion"))
				.isEqualTo(DeliveryCompletionOutcome.COMPLETED);

		DeliveryDocument completed = findDelivery("order-completion");
		DeliveryDocument nextDelivery = findDelivery("order-pending-after-completion");
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(completed.status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(nextDelivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(13);
		assertThat(driver.activeAssignmentId()).isEqualTo(nextDelivery.assignmentId());

		assertThat(deliveryCompletionService.complete("assignment-completion"))
				.isEqualTo(DeliveryCompletionOutcome.ALREADY_COMPLETED);
		assertThat(findDelivery("order-completion").status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(mongoTemplate.findById("driver-01", DriverDocument.class).activeAssignmentId())
				.isEqualTo(nextDelivery.assignmentId());
	}

	@Test
	void ignoresUnknownCompletionCallbackWithoutChangingDriver() {
		setDriver("driver-01", DriverState.YELLOW, 9, "assignment-active");

		assertThat(deliveryCompletionService.complete("assignment-unknown"))
				.isEqualTo(DeliveryCompletionOutcome.UNKNOWN_ASSIGNMENT);

		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(9);
		assertThat(driver.activeAssignmentId()).isEqualTo("assignment-active");
	}

	@Test
	void ignoresCompletionWhenDriverDoesNotOwnTheAssignment() {
		createAssignedDelivery("order-mismatched", "event-mismatched", "assignment-mismatched", "driver-01");
		setDriver("driver-01", DriverState.YELLOW, 9, "different-assignment");

		assertThat(deliveryCompletionService.complete("assignment-mismatched"))
				.isEqualTo(DeliveryCompletionOutcome.ASSIGNMENT_MISMATCH);

		assertThat(findDelivery("order-mismatched").status()).isEqualTo(DeliveryStatus.ASSIGNED);
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(9);
		assertThat(driver.activeAssignmentId()).isEqualTo("different-assignment");
	}

	private void createPendingDelivery(String orderId, String eventId, Instant requestedAt) {
		mongoTemplate.insert(new DeliveryDocument(
				null,
				orderId,
				eventId,
				null,
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.PENDING,
				requestedAt,
				null,
				null,
				null,
				null,
				null));
	}

	private void createAssignedDelivery(String orderId, String eventId, String assignmentId, String driverId) {
		mongoTemplate.insert(new DeliveryDocument(
				null,
				orderId,
				eventId,
				assignmentId,
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.ASSIGNED,
				Instant.parse("2026-12-08T08:00:00Z"),
				Instant.parse("2026-12-08T08:01:00Z"),
				driverId,
				null,
				null,
				null));
	}

	private DeliveryDocument findDelivery(String orderId) {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is(orderId)),
				DeliveryDocument.class);
	}

	private void setDriver(String driverId, DriverState state, long stateVersion, String activeAssignmentId) {
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(driverId)),
				new Update()
						.set("state", state)
						.set("stateVersion", stateVersion)
						.set("stateChangedAt", Instant.parse("2026-12-08T08:00:00Z"))
						.set("activeAssignmentId", activeAssignmentId),
				DriverDocument.class);
	}

	private void resetDrivers() {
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
}
