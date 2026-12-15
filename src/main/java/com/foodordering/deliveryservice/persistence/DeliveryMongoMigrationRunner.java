package com.foodordering.deliveryservice.persistence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "delivery.migration.execute", havingValue = "true")
public class DeliveryMongoMigrationRunner implements ApplicationRunner, Ordered {

	private static final Logger LOGGER = LoggerFactory.getLogger(DeliveryMongoMigrationRunner.class);

	private final ObjectProvider<DeliveryMongoMigrationService> migrationServiceProvider;
	private final Environment environment;

	public DeliveryMongoMigrationRunner(
			ObjectProvider<DeliveryMongoMigrationService> migrationServiceProvider,
			Environment environment) {
		this.migrationServiceProvider = migrationServiceProvider;
		this.environment = environment;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (!environment.acceptsProfiles(Profiles.of("migration"))) {
			throw new IllegalStateException(
					"MongoDB migration requires the Spring 'migration' profile; no migration was run.");
		}
		DeliveryMongoMigrationService migrationService = migrationServiceProvider.getIfAvailable();
		if (migrationService == null) {
			throw new IllegalStateException(
					"MongoDB migration service is unavailable; verify the migration profile configuration.");
		}

		DeliveryMongoMigrationService.MigrationSummary summary = migrationService.migrate();
		LOGGER.info(
				"MongoDB migration verified: drivers={}, deliveries={}, simulator_dispatch={}, driver_transitions={}.",
				summary.drivers(),
				summary.deliveries(),
				summary.simulatorDispatches(),
				summary.driverTransitions());
	}

	@Override
	public int getOrder() {
		return Ordered.HIGHEST_PRECEDENCE;
	}
}
