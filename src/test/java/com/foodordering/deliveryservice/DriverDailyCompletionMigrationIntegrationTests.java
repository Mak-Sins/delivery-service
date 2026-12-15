package com.foodordering.deliveryservice;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

class DriverDailyCompletionMigrationIntegrationTests {

	private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");

	@Test
	void backfillsCompletedDeliveriesForTheCurrentBusinessDate() {
		PostgreSQLContainer database = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
		database.start();
		try {
			DriverManagerDataSource dataSource = new DriverManagerDataSource(
					database.getJdbcUrl(),
					database.getUsername(),
					database.getPassword());

			Flyway.configure()
					.dataSource(dataSource)
					.locations("classpath:db/migration")
					.target(MigrationVersion.fromVersion("1"))
					.load()
					.migrate();

			JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
			LocalDate businessDate = jdbcTemplate.queryForObject(
					"SELECT (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Belgrade')::date",
					LocalDate.class);
			Instant currentDateCompletion = businessDate.atTime(12, 0).atZone(BUSINESS_ZONE).toInstant();
			Instant previousDateCompletion = businessDate.minusDays(1).atTime(12, 0).atZone(BUSINESS_ZONE).toInstant();

			insertDriver(jdbcTemplate, "driver-01", currentDateCompletion);
			insertDriver(jdbcTemplate, "driver-02", currentDateCompletion);
			insertCompletedDelivery(jdbcTemplate, "delivery-current-1", "driver-01", currentDateCompletion);
			insertCompletedDelivery(
					jdbcTemplate, "delivery-current-2", "driver-01", currentDateCompletion.minusSeconds(60));
			insertCompletedDelivery(jdbcTemplate, "delivery-current-3", "driver-02", currentDateCompletion);
			insertCompletedDelivery(jdbcTemplate, "delivery-previous", "driver-01", previousDateCompletion);

			Flyway.configure()
					.dataSource(dataSource)
					.locations("classpath:db/migration")
					.load()
					.migrate();

			assertThat(countFor(jdbcTemplate, "driver-01", businessDate)).isEqualTo(2L);
			assertThat(countFor(jdbcTemplate, "driver-02", businessDate)).isEqualTo(1L);
			assertThat(countFor(jdbcTemplate, "driver-01", businessDate.minusDays(1))).isNull();
		} finally {
			database.stop();
		}
	}

	private static void insertDriver(JdbcTemplate jdbcTemplate, String driverId, Instant stateChangedAt) {
		jdbcTemplate.update("""
				INSERT INTO drivers (
				    driver_id, city, state, state_version, state_changed_at
				) VALUES (?, 'Beograd', 'GREEN', 0, ?)
				""",
				driverId,
				Timestamp.from(stateChangedAt));
	}

	private static void insertCompletedDelivery(
			JdbcTemplate jdbcTemplate,
			String deliveryId,
			String driverId,
			Instant completedAt) {
		jdbcTemplate.update("""
				INSERT INTO deliveries (
				    delivery_id, order_id, event_id, assignment_id, delivery_city, delivery_street_name,
				    delivery_house_number, status, requested_at, assigned_at, assigned_driver_id,
				    completion_due_at, completion_event_id, completed_at
				) VALUES (?, ?, ?, ?, 'Beograd', 'Teslina', 10, 'COMPLETED', ?, ?, ?, ?, ?, ?)
				""",
				deliveryId,
				"order-" + deliveryId,
				"event-" + deliveryId,
				"assignment-" + deliveryId,
				Timestamp.from(completedAt.minusSeconds(300)),
				Timestamp.from(completedAt.minusSeconds(60)),
				driverId,
				Timestamp.from(completedAt),
				"completion-" + deliveryId,
				Timestamp.from(completedAt));
	}

	private static Long countFor(JdbcTemplate jdbcTemplate, String driverId, LocalDate completionDate) {
		return jdbcTemplate.query("""
				SELECT completed_count
				FROM driver_daily_completions
				WHERE driver_id = ? AND completion_date = ?
				""",
				resultSet -> resultSet.next() ? resultSet.getLong("completed_count") : null,
				driverId,
				completionDate);
	}
}
