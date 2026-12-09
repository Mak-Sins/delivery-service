package com.foodordering.deliveryservice.persistence;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
public class MongoPersistenceConfiguration {

	@Bean
	MongoTransactionManager transactionManager(MongoDatabaseFactory databaseFactory) {
		return new MongoTransactionManager(databaseFactory);
	}

	@Bean
	@Order(Ordered.HIGHEST_PRECEDENCE)
	ApplicationRunner ensureMongoIndexes(MongoTemplate mongoTemplate) {
		return args -> {
			IndexOperations driverIndexes = mongoTemplate.indexOps(DriverDocument.class);
			driverIndexes.createIndex(new Index()
					.on("city", Direction.ASC)
					.on("state", Direction.ASC)
					.named("driver_city_state_idx"));

			IndexOperations deliveryIndexes = mongoTemplate.indexOps(DeliveryDocument.class);
			deliveryIndexes.createIndex(new Index()
					.on("orderId", Direction.ASC)
					.unique()
					.named("delivery_order_id_unique"));
			deliveryIndexes.createIndex(new Index()
					.on("eventId", Direction.ASC)
					.unique()
					.named("delivery_event_id_unique"));
			deliveryIndexes.createIndex(new Index()
					.on("assignmentId", Direction.ASC)
					.unique()
					.sparse()
					.named("delivery_assignment_id_unique"));
			deliveryIndexes.createIndex(new Index()
					.on("address.city", Direction.ASC)
					.on("status", Direction.ASC)
					.on("requestedAt", Direction.ASC)
					.named("delivery_city_status_requested_at_idx"));

			IndexOperations dispatchIndexes = mongoTemplate.indexOps(SimulatorDispatchDocument.class);
			dispatchIndexes.createIndex(new Index()
					.on("status", Direction.ASC)
					.on("nextAttemptAt", Direction.ASC)
					.on("createdAt", Direction.ASC)
					.named("simulator_dispatch_due_idx"));
			dispatchIndexes.createIndex(new Index()
					.on("status", Direction.ASC)
					.on("leaseUntil", Direction.ASC)
					.named("simulator_dispatch_lease_idx"));
		};
	}
}
