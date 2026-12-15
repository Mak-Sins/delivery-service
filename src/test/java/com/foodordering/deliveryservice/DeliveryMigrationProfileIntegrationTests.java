package com.foodordering.deliveryservice;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("migration")
@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryMigrationProfileIntegrationTests extends AbstractPostgresIntegrationTest {

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private ApplicationContext applicationContext;

	@DynamicPropertySource
	static void configureMongoSource(DynamicPropertyRegistry registry) {
		registry.add("MONGODB_URI", () -> "mongodb://localhost:27017/delivery?replicaSet=rs0");
	}

	@Test
	void configuresMongoTemplateOnlyWhenMigrationProfileIsActive() {
		assertThat(mongoTemplate).isNotNull();
		assertThat(applicationContext.containsBean("driverSeeder")).isFalse();
		assertThat(applicationContext.containsBean("simulatorDispatchWorker")).isFalse();
	}
}
