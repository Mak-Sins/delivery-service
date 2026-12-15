package com.foodordering.deliveryservice.persistence;

import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("migration")
public class DeliveryMongoMigrationService {

	private final MongoTemplate mongoTemplate;
	private final DeliveryJdbcRepository repository;
	private final JdbcTemplate jdbcTemplate;
	private final TransactionTemplate transactionTemplate;

	public DeliveryMongoMigrationService(
			MongoTemplate mongoTemplate,
			DeliveryJdbcRepository repository,
			JdbcTemplate jdbcTemplate,
			PlatformTransactionManager transactionManager) {
		this.mongoTemplate = mongoTemplate;
		this.repository = repository;
		this.jdbcTemplate = jdbcTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public MigrationSummary migrate() {
		List<DriverDocument> drivers = mongoTemplate.findAll(DriverDocument.class);
		List<DeliveryDocument> deliveries = mongoTemplate.findAll(DeliveryDocument.class);
		List<SimulatorDispatchDocument> dispatches = mongoTemplate.findAll(SimulatorDispatchDocument.class);
		List<DriverTransitionDocument> transitions = mongoTemplate.findAll(DriverTransitionDocument.class);

		MigrationSummary summary = transactionTemplate.execute(status -> {
			migrateCollection("drivers", drivers, DriverDocument::id, repository::findDriverById,
					repository::insertDriver);
			migrateCollection("deliveries", deliveries, DeliveryDocument::id, repository::findDeliveryById,
					repository::insertDelivery);
			migrateCollection("simulator_dispatch", dispatches, SimulatorDispatchDocument::id,
					repository::findDispatchById, repository::insertDispatch);
			migrateCollection("driver_transitions", transitions, DriverTransitionDocument::transitionId,
					repository::findTransitionById, repository::insertTransition);

			verifyCollection("drivers", drivers, DriverDocument::id, repository::findDriverById);
			verifyCollection("deliveries", deliveries, DeliveryDocument::id, repository::findDeliveryById);
			verifyCollection("simulator_dispatch", dispatches, SimulatorDispatchDocument::id,
					repository::findDispatchById);
			verifyCollection("driver_transitions", transitions, DriverTransitionDocument::transitionId,
					repository::findTransitionById);

			return new MigrationSummary(drivers.size(), deliveries.size(), dispatches.size(), transitions.size());
		});
		if (summary == null) {
			throw new IllegalStateException("PostgreSQL migration transaction returned no verification result.");
		}
		return summary;
	}

	private <T> void migrateCollection(
			String collection,
			List<T> sourceDocuments,
			Function<T, String> identifier,
			Function<String, T> targetLookup,
			ToIntFunction<T> targetInsert) {
		for (T sourceDocument : sourceDocuments) {
			String id = identifier.apply(sourceDocument);
			T existing = targetLookup.apply(id);
			if (existing != null) {
				if (!existing.equals(sourceDocument)) {
					throw conflict(collection, id);
				}
				continue;
			}

			try {
				if (targetInsert.applyAsInt(sourceDocument) != 1) {
					throw new IllegalStateException(
							"PostgreSQL did not insert MongoDB " + collection + " document " + id + ".");
				}
			} catch (DataIntegrityViolationException exception) {
				throw new IllegalStateException(
						"PostgreSQL rejected MongoDB " + collection + " document " + id
								+ "; resolve the conflicting or invalid source state before retrying.",
						exception);
			}
		}
	}

	private <T> void verifyCollection(
			String table,
			List<T> sourceDocuments,
			Function<T, String> identifier,
			Function<String, T> targetLookup) {
		for (T sourceDocument : sourceDocuments) {
			String id = identifier.apply(sourceDocument);
			T migratedDocument = targetLookup.apply(id);
			if (!sourceDocument.equals(migratedDocument)) {
				throw conflict(table, id);
			}
		}

		Long targetCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
		if (targetCount == null || targetCount != sourceDocuments.size()) {
			throw new IllegalStateException(
					"MongoDB/PostgreSQL count mismatch for " + table + ": source="
							+ sourceDocuments.size() + ", target=" + targetCount + ".");
		}
	}

	private static IllegalStateException conflict(String collection, String id) {
		return new IllegalStateException(
				"MongoDB/PostgreSQL conflict for " + collection + " document " + id
						+ ": target values differ from the source; no target data was changed.");
	}

	public record MigrationSummary(int drivers, int deliveries, int simulatorDispatches, int driverTransitions) {
	}
}
