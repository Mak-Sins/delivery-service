package com.foodordering.deliveryservice;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryAssignmentIntegrationTests extends AbstractMongoIntegrationTest {

	private static final String ASSIGNMENT_ORDER_ID = "123e4567-e89b-12d3-a456-426614174010";

	@Autowired
	private DeliveryAssignmentService assignmentService;

	@Autowired
	private DeliveryRequestedListener listener;

	@Autowired
	private MongoTemplate mongoTemplate;

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@BeforeEach
	void clearDeliveries() {
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		resetDrivers();
	}

	@AfterEach
	void restoreSeededDrivers() {
		resetDrivers();
	}

	@Test
	void leavesDeliveryPendingWhenOnlyAnotherCityHasGreenDrivers() {
		createPendingDelivery("order-city-match", "event-city-match", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		setDriverGreen("driver-05", 4);

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();

		DeliveryDocument delivery = findDelivery("order-city-match");
		assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING);
		DriverDocument unrelatedCityDriver = mongoTemplate.findById("driver-05", DriverDocument.class);
		assertThat(unrelatedCityDriver.state()).isEqualTo(DriverState.GREEN);
		assertThat(unrelatedCityDriver.activeAssignmentId()).isNull();
	}

	@Test
	void assignsOldestPendingDeliveryWhenMatchingDriverBecomesGreen() {
		createPendingDelivery("order-oldest", "event-oldest", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		createPendingDelivery("order-newer", "event-newer", "Beograd",
				Instant.parse("2026-12-08T10:01:00Z"));

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();
		assertThat(findDelivery("order-oldest").status()).isEqualTo(DeliveryStatus.PENDING);
		assertThat(findDelivery("order-newer").status()).isEqualTo(DeliveryStatus.PENDING);

		setDriverGreen("driver-01", 7);
		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isTrue();

		DeliveryDocument oldest = findDelivery("order-oldest");
		DeliveryDocument newer = findDelivery("order-newer");
		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(oldest.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(oldest.assignedDriverId()).isEqualTo("driver-01");
		assertThat(oldest.assignmentId()).isNotBlank();
		assertThat(newer.status()).isEqualTo(DeliveryStatus.PENDING);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.stateVersion()).isEqualTo(8);
		assertThat(driver.activeAssignmentId()).isEqualTo(oldest.assignmentId());
	}

	@Test
	void assignsAnIncomingRequestBeforeAcknowledgingIt() throws Exception {
		setDriverGreen("driver-01", 2);
		Channel channel = mock(Channel.class);
		doAnswer(invocation -> {
			DeliveryDocument delivery = findDelivery(ASSIGNMENT_ORDER_ID);
			DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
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
		createPendingDelivery("order-concurrent-1", "event-concurrent-1", "Beograd",
				Instant.parse("2026-12-08T10:00:00Z"));
		createPendingDelivery("order-concurrent-2", "event-concurrent-2", "Beograd",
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

		List<DeliveryDocument> assigned = mongoTemplate.find(
				Query.query(Criteria.where("status").is(DeliveryStatus.ASSIGNED)),
				DeliveryDocument.class);
		assertThat(assigned).hasSize(1);
		assertThat(assigned.get(0).assignedDriverId()).isEqualTo("driver-01");
		assertThat(findDelivery("order-concurrent-1").status())
				.isNotEqualTo(findDelivery("order-concurrent-2").status());

		DriverDocument driver = mongoTemplate.findById("driver-01", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.activeAssignmentId()).isEqualTo(assigned.get(0).assignmentId());
	}

	private boolean assignWhenReleased(CountDownLatch ready, CountDownLatch start) throws InterruptedException {
		ready.countDown();
		if (!start.await(10, TimeUnit.SECONDS)) {
			throw new IllegalStateException("Timed out waiting to start concurrent assignment.");
		}
		return assignmentService.assignNextPendingDelivery("Beograd");
	}

	private void createPendingDelivery(String orderId, String eventId, String city, Instant requestedAt) {
		mongoTemplate.insert(new DeliveryDocument(
				null,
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

	private DeliveryDocument findDelivery(String orderId) {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is(orderId)),
				DeliveryDocument.class);
	}

	private void setDriverGreen(String driverId, long stateVersion) {
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(driverId)),
				new Update()
						.set("state", DriverState.GREEN)
						.set("stateVersion", stateVersion)
						.set("stateChangedAt", Instant.parse("2026-12-08T09:00:00Z"))
						.set("nextTransitionAt", Instant.parse("2026-12-08T09:01:00Z"))
						.unset("activeAssignmentId"),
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
}
