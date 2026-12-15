package com.foodordering.deliveryservice;

import java.time.Instant;
import java.util.List;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryMongoMigrationService;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.DriverTransitionDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@ActiveProfiles("migration")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"spring.rabbitmq.dynamic=false",
		"delivery.dispatch.enabled=false",
		"delivery.migration.execute=false"
})
class DeliveryMongoMigrationIntegrationTests {

	private static final Instant BASE_TIME = Instant.parse("2026-12-01T10:15:30.123Z");

	@Container
	private static final PostgreSQLContainer POSTGRES =
			new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

	@Container
	private static final GenericContainer<?> MONGODB = new GenericContainer<>(
			DockerImageName.parse("mongo:8.0"))
			.withExposedPorts(27017)
			.waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1));

	@Autowired
	private DeliveryMongoMigrationService migrationService;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@DynamicPropertySource
	static void configureMongoSource(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add(
				"MONGODB_URI",
				() -> "mongodb://" + MONGODB.getHost() + ":" + MONGODB.getFirstMappedPort()
						+ "/delivery?directConnection=true");
	}

	@BeforeEach
	void clearMigrationData() {
		Query all = new Query();
		mongoTemplate.remove(all, DriverDocument.class);
		mongoTemplate.remove(all, DeliveryDocument.class);
		mongoTemplate.remove(all, SimulatorDispatchDocument.class);
		mongoTemplate.remove(all, DriverTransitionDocument.class);
		jdbcTemplate.update("DELETE FROM driver_transitions");
		jdbcTemplate.update("DELETE FROM simulator_dispatch");
		jdbcTemplate.update("UPDATE drivers SET state = 'RED', active_assignment_id = NULL");
		jdbcTemplate.update("DELETE FROM deliveries");
		jdbcTemplate.update("DELETE FROM drivers");
	}

	@Test
	void migratesAllFourCollectionsPreservesValuesAndAllowsAnExactRetry() {
		Fixture fixture = insertRepresentativeSourceData();

		DeliveryMongoMigrationService.MigrationSummary summary = migrationService.migrate();

		assertThat(summary).isEqualTo(new DeliveryMongoMigrationService.MigrationSummary(2, 3, 1, 1));
		assertThat(repository.findDriverById(fixture.activeDriver().id())).isEqualTo(fixture.activeDriver());
		assertThat(repository.findDriverById(fixture.completedDriver().id())).isEqualTo(fixture.completedDriver());
		for (DeliveryDocument delivery : fixture.deliveries()) {
			assertThat(repository.findDeliveryById(delivery.id())).isEqualTo(delivery);
		}
		assertThat(repository.findDispatchById(fixture.dispatch().id())).isEqualTo(fixture.dispatch());
		assertThat(repository.findTransitionById(fixture.transition().transitionId()))
				.isEqualTo(fixture.transition());

		assertThat(migrationService.migrate()).isEqualTo(summary);
		assertThat(count("drivers")).isEqualTo(2);
		assertThat(count("deliveries")).isEqualTo(3);
		assertThat(count("simulator_dispatch")).isEqualTo(1);
		assertThat(count("driver_transitions")).isEqualTo(1);
	}

	@Test
	void doesNotOverwriteConflictingTargetRowsAndRollsBackEarlierInserts() {
		DriverDocument sourceDriver = new DriverDocument(
				"new-driver", "Beograd", DriverState.GREEN, 2, BASE_TIME, null, null);
		DeliveryDocument sourceDelivery = pendingDelivery("delivery-conflict", "source-order");
		mongoTemplate.insert(sourceDriver);
		mongoTemplate.insert(sourceDelivery);
		jdbcTemplate.update("""
				INSERT INTO deliveries (
				    delivery_id, order_id, event_id, delivery_city, delivery_street_name,
				    delivery_house_number, status, requested_at
				) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
				""",
				sourceDelivery.id(),
				"target-order",
				"target-event",
				"Beograd",
				"Teslina",
				12,
				java.sql.Timestamp.from(BASE_TIME));

		assertThatThrownBy(migrationService::migrate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("MongoDB/PostgreSQL conflict for deliveries");

		assertThat(repository.findDriverById(sourceDriver.id())).isNull();
		assertThat(count("deliveries")).isEqualTo(1);
		assertThat(jdbcTemplate.queryForObject(
				"SELECT order_id FROM deliveries WHERE delivery_id = ?",
				String.class,
				sourceDelivery.id())).isEqualTo("target-order");
	}

	@Test
	void rejectsTargetCountsThatExceedTheSourceAndRollsBackTheImport() {
		DriverDocument sourceDriver = new DriverDocument(
				"source-driver", "Novi Sad", DriverState.RED, 4, BASE_TIME, BASE_TIME.plusSeconds(30), null);
		mongoTemplate.insert(sourceDriver);
		jdbcTemplate.update("""
				INSERT INTO drivers (
				    driver_id, city, state, state_version, state_changed_at
				) VALUES ('target-only-driver', 'Niš', 'RED', 0, ?)
				""", java.sql.Timestamp.from(BASE_TIME));

		assertThatThrownBy(migrationService::migrate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("MongoDB/PostgreSQL count mismatch for drivers");

		assertThat(repository.findDriverById(sourceDriver.id())).isNull();
		assertThat(count("drivers")).isEqualTo(1);
	}

	private Fixture insertRepresentativeSourceData() {
		Instant assignedAt = BASE_TIME.plusSeconds(10);
		Instant completionDueAt = BASE_TIME.plusSeconds(90);
		DriverDocument activeDriver = new DriverDocument(
				"driver-active",
				"Beograd",
				DriverState.YELLOW,
				9,
				assignedAt,
				completionDueAt,
				"assignment-active");
		DriverDocument completedDriver = new DriverDocument(
				"driver-completed",
				"Novi Sad",
				DriverState.RED,
				4,
				BASE_TIME.plusSeconds(35),
				BASE_TIME.plusSeconds(65),
				null);
		List<DeliveryDocument> deliveries = List.of(
				pendingDelivery("delivery-pending", "order-pending"),
				new DeliveryDocument(
						"delivery-active",
						"order-active",
						"event-active",
						"assignment-active",
						new DeliveryAddress("Beograd", "Teslina", 17),
						DeliveryStatus.ASSIGNED,
						BASE_TIME,
						assignedAt,
						activeDriver.id(),
						completionDueAt,
						null,
						null),
				new DeliveryDocument(
						"delivery-completed",
						"order-completed",
						"event-completed",
						"assignment-completed",
						new DeliveryAddress("Novi Sad", "Mikrijeva", 8),
						DeliveryStatus.COMPLETED,
						BASE_TIME.minusSeconds(60),
						BASE_TIME.minusSeconds(30),
						completedDriver.id(),
						BASE_TIME.minusSeconds(10),
						"completion-event",
						BASE_TIME.minusSeconds(5)));
		SimulatorDispatchDocument dispatch = new SimulatorDispatchDocument(
				"assignment-active",
				"order-active",
				activeDriver.id(),
				completionDueAt,
				SimulatorDispatchStatus.IN_PROGRESS,
				3,
				BASE_TIME.plusSeconds(20),
				BASE_TIME.plusSeconds(25),
				"lease-token",
				assignedAt,
				BASE_TIME.plusSeconds(15),
				null,
				"HTTP_TIMEOUT");
		DriverTransitionDocument transition = new DriverTransitionDocument(
				"transition-completed",
				completedDriver.id(),
				DriverState.GREEN,
				3,
				DriverState.RED,
				completedDriver.stateChangedAt(),
				completedDriver.nextTransitionAt());

		mongoTemplate.insertAll(List.of(activeDriver, completedDriver));
		mongoTemplate.insertAll(deliveries);
		mongoTemplate.insert(dispatch);
		mongoTemplate.insert(transition);
		return new Fixture(activeDriver, completedDriver, deliveries, dispatch, transition);
	}

	private static DeliveryDocument pendingDelivery(String deliveryId, String orderId) {
		return new DeliveryDocument(
				deliveryId,
				orderId,
				"event-" + orderId,
				null,
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.PENDING,
				BASE_TIME,
				null,
				null,
				null,
				null,
				null);
	}

	private long count(String table) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
	}

	private record Fixture(
			DriverDocument activeDriver,
			DriverDocument completedDriver,
			List<DeliveryDocument> deliveries,
			SimulatorDispatchDocument dispatch,
			DriverTransitionDocument transition) {
	}
}
