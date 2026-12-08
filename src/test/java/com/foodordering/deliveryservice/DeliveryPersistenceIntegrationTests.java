package com.foodordering.deliveryservice;

import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverSeeder;
import com.foodordering.deliveryservice.persistence.DriverState;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryPersistenceIntegrationTests extends AbstractMongoIntegrationTest {

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private DriverSeeder driverSeeder;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@BeforeEach
	void clearCollections() {
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		mongoTemplate.remove(Query.query(Criteria.where("_id").is("driver-transaction")), DriverDocument.class);
	}

	@Test
	void createsRequiredUniqueAndLookupIndexes() {
		Map<String, IndexInfo> driverIndexes = mongoTemplate.indexOps(DriverDocument.class).getIndexInfo().stream()
				.collect(Collectors.toMap(IndexInfo::getName, index -> index));
		Map<String, IndexInfo> deliveryIndexes = mongoTemplate.indexOps(DeliveryDocument.class).getIndexInfo().stream()
				.collect(Collectors.toMap(IndexInfo::getName, index -> index));

		assertThat(driverIndexes).containsKey("driver_city_state_idx");
		assertThat(deliveryIndexes).containsKeys(
				"delivery_order_id_unique",
				"delivery_event_id_unique",
				"delivery_assignment_id_unique",
				"delivery_city_status_requested_at_idx");
		assertThat(deliveryIndexes.get("delivery_order_id_unique").isUnique()).isTrue();
		assertThat(deliveryIndexes.get("delivery_event_id_unique").isUnique()).isTrue();
		assertThat(deliveryIndexes.get("delivery_assignment_id_unique").isUnique()).isTrue();
		assertThat(deliveryIndexes.get("delivery_assignment_id_unique").isSparse()).isTrue();
	}

	@Test
	void uniqueIndexesRejectDuplicateOrderEventAndAssignmentIds() {
		mongoTemplate.insert(delivery("order-1", "event-1", "assignment-1"));

		assertThatThrownBy(() -> mongoTemplate.insert(delivery("order-1", "event-2", "assignment-2")))
				.isInstanceOf(DuplicateKeyException.class);
		assertThatThrownBy(() -> mongoTemplate.insert(delivery("order-2", "event-1", "assignment-2")))
				.isInstanceOf(DuplicateKeyException.class);
		assertThatThrownBy(() -> mongoTemplate.insert(delivery("order-2", "event-2", "assignment-1")))
				.isInstanceOf(DuplicateKeyException.class);
		mongoTemplate.insert(pendingDelivery("order-pending-1", "event-pending-1"));
		mongoTemplate.insert(pendingDelivery("order-pending-2", "event-pending-2"));
	}

	@Test
	void replicaSetTransactionRollsBackDriverAndDeliveryWritesTogether() {
		Document hello = mongoTemplate.executeCommand(new Document("hello", 1));
		assertThat(hello.getString("setName")).isNotBlank();

		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
			mongoTemplate.insert(driver("driver-transaction", "Beograd", DriverState.YELLOW));
			mongoTemplate.insert(delivery("order-transaction", "event-transaction", "assignment-transaction"));
			throw new IllegalStateException("rollback transaction");
		})).isInstanceOf(IllegalStateException.class).hasMessage("rollback transaction");

		assertThat(mongoTemplate.findById("driver-transaction", DriverDocument.class)).isNull();
		assertThat(mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is("order-transaction")),
				DeliveryDocument.class)).isNull();
	}

	@Test
	void seedsTwentyDriversAndPreservesExistingStateAndDeadline() {
		var seededDrivers = mongoTemplate.findAll(DriverDocument.class);
		assertThat(seededDrivers).hasSize(20);
		assertThat(seededDrivers)
				.allSatisfy(driver -> {
					assertThat(driver.state()).isEqualTo(DriverState.RED);
					assertThat(driver.nextTransitionAt()).isAfter(driver.stateChangedAt().plusSeconds(14));
					assertThat(driver.nextTransitionAt()).isBefore(driver.stateChangedAt().plusSeconds(61));
				});
		assertThat(seededDrivers.stream()
				.collect(Collectors.groupingBy(DriverDocument::city, Collectors.counting())))
				.containsExactlyInAnyOrderEntriesOf(Map.of(
						"Beograd", 4L,
						"Novi Sad", 4L,
						"Niš", 4L,
						"Kragujevac", 4L,
						"Subotica", 4L));
		driverSeeder.run(new DefaultApplicationArguments());
		assertThat(mongoTemplate.findAll(DriverDocument.class)).hasSize(20);

		DriverDocument originalDriver = mongoTemplate.findById("driver-01", DriverDocument.class);
		Instant changedAt = Instant.parse("2026-01-02T03:04:05Z");
		Instant existingDeadline = Instant.parse("2026-01-02T03:05:05Z");
		try {
			mongoTemplate.save(new DriverDocument(
					"driver-01",
					"Beograd",
					DriverState.GREEN,
					7,
					changedAt,
					existingDeadline,
					null));

			driverSeeder.run(new DefaultApplicationArguments());

			DriverDocument preservedDriver = mongoTemplate.findById("driver-01", DriverDocument.class);
			assertThat(preservedDriver).isNotNull();
			assertThat(preservedDriver.state()).isEqualTo(DriverState.GREEN);
			assertThat(preservedDriver.stateVersion()).isEqualTo(7);
			assertThat(preservedDriver.stateChangedAt()).isEqualTo(changedAt);
			assertThat(preservedDriver.nextTransitionAt()).isEqualTo(existingDeadline);
			assertThat(mongoTemplate.findAll(DriverDocument.class)).hasSize(20);
		} finally {
			mongoTemplate.save(originalDriver);
		}
	}

	private static DeliveryDocument delivery(String orderId, String eventId, String assignmentId) {
		return new DeliveryDocument(
				null,
				orderId,
				eventId,
				assignmentId,
				new DeliveryAddress("Beograd", "Teslina", 17),
				DeliveryStatus.ASSIGNED,
				Instant.parse("2026-01-02T03:04:05Z"),
				Instant.parse("2026-01-02T03:04:10Z"),
				"driver-01",
				Instant.parse("2026-01-02T03:04:30Z"),
				null,
				null);
	}

	private static DeliveryDocument pendingDelivery(String orderId, String eventId) {
		return new DeliveryDocument(
				null,
				orderId,
				eventId,
				null,
				new DeliveryAddress("Beograd", "Teslina", 17),
				DeliveryStatus.PENDING,
				Instant.parse("2026-01-02T03:04:05Z"),
				null,
				null,
				null,
				null,
				null);
	}

	private static DriverDocument driver(String id, String city, DriverState state) {
		return new DriverDocument(id, city, state, 0, Instant.now(), null, "assignment-transaction");
	}
}
