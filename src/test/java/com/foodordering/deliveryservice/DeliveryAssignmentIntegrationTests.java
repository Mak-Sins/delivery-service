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
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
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

		assertThat(assignmentService.assignNextPendingDelivery("Beograd")).isFalse();

		DeliveryDocument delivery = repository.findDeliveryByOrderId("order-city-match");
		assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING);
		DriverDocument unrelatedCityDriver = repository.findDriverById("driver-05");
		assertThat(unrelatedCityDriver.state()).isEqualTo(DriverState.GREEN);
		assertThat(unrelatedCityDriver.activeAssignmentId()).isNull();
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
		assertThat(repository.findDeliveryByOrderId("order-concurrent-1").status())
				.isNotEqualTo(repository.findDeliveryByOrderId("order-concurrent-2").status());

		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.YELLOW);
		assertThat(driver.activeAssignmentId()).isEqualTo(assigned.get(0).assignmentId());
	}

	@Test
	void rollsBackDriverAndDeliveryWhenDispatchInsertFails() {
		DeliveryTestData.createPendingDelivery(
				repository, "order-rollback", "event-rollback", "Beograd", Instant.now());
		setDriverGreen("driver-01", 0);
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

		assertThat(repository.findDeliveryByOrderId("order-rollback").status())
				.isEqualTo(DeliveryStatus.PENDING);
		DriverDocument driver = repository.findDriverById("driver-01");
		assertThat(driver.state()).isEqualTo(DriverState.GREEN);
		assertThat(driver.activeAssignmentId()).isNull();
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM simulator_dispatch", Long.class)).isZero();
	}

	private boolean assignWhenReleased(CountDownLatch ready, CountDownLatch start) throws InterruptedException {
		ready.countDown();
		if (!start.await(10, TimeUnit.SECONDS)) {
			throw new IllegalStateException("Timed out waiting to start concurrent assignment.");
		}
		return assignmentService.assignNextPendingDelivery("Beograd");
	}

	private void setDriverGreen(String driverId, long stateVersion) {
		DeliveryTestData.setDriver(
				jdbcTemplate,
				driverId,
				DriverState.GREEN,
				stateVersion,
				Instant.parse("2026-12-08T09:00:00Z"),
				Instant.parse("2026-12-08T09:01:00Z"),
				null);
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
