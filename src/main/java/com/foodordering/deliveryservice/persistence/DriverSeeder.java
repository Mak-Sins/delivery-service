package com.foodordering.deliveryservice.persistence;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!migration")
@ConditionalOnProperty(name = "delivery.migration.execute", havingValue = "false", matchIfMissing = true)
public class DriverSeeder implements ApplicationRunner {

	private static final Logger LOGGER = LoggerFactory.getLogger(DriverSeeder.class);
	private static final long RETRY_DELAY_MILLIS = 30000;
	private static final int LEGACY_DRIVER_COUNT = 20;
	private static final int LEGACY_DRIVERS_PER_CITY = 4;
	private static final int PREVIOUS_DRIVERS_PER_CITY = 40;
	private static final int DRIVERS_PER_CITY = 100;
	private static final List<String> CITIES = List.of(
			"Beograd",
			"Novi Sad",
			"Niš",
			"Kragujevac",
			"Subotica");
	private static final int PREVIOUS_DRIVER_COUNT = CITIES.size() * PREVIOUS_DRIVERS_PER_CITY;

	private final DeliveryJdbcRepository repository;
	private volatile boolean seeded;

	public DriverSeeder(DeliveryJdbcRepository repository) {
		this.repository = repository;
	}

	@Override
	public void run(ApplicationArguments args) {
		seedMissingDrivers();
	}

	@Scheduled(fixedDelay = RETRY_DELAY_MILLIS)
	void retrySeedIfDatabaseWasUnavailable() {
		if (!seeded) {
			seedMissingDrivers();
		}
	}

	private void seedMissingDrivers() {
		Instant now = Instant.now();
		try {
			for (int index = 0; index < CITIES.size() * DRIVERS_PER_CITY; index++) {
				String driverId = "driver-%02d".formatted(index + 1);
				int cityIndex = cityIndexFor(index);
				String city = CITIES.get(cityIndex);
				Instant firstTransitionAt = now.plusSeconds(ThreadLocalRandom.current().nextLong(15, 61));
				repository.seedDriver(driverId, city, now, firstTransitionAt);
			}
			seeded = true;
		} catch (CannotGetJdbcConnectionException exception) {
			LOGGER.warn("Driver seeding deferred until PostgreSQL is available.", exception);
		}
	}

	private static int cityIndexFor(int driverIndex) {
		if (driverIndex < LEGACY_DRIVER_COUNT) {
			return driverIndex / LEGACY_DRIVERS_PER_CITY;
		}
		if (driverIndex < PREVIOUS_DRIVER_COUNT) {
			return (driverIndex - LEGACY_DRIVER_COUNT)
					/ (PREVIOUS_DRIVERS_PER_CITY - LEGACY_DRIVERS_PER_CITY);
		}
		return (driverIndex - PREVIOUS_DRIVER_COUNT)
				/ (DRIVERS_PER_CITY - PREVIOUS_DRIVERS_PER_CITY);
	}
}
