package com.foodordering.deliveryservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"spring.rabbitmq.listener.simple.auto-startup=false",
				"spring.flyway.enabled=false",
				"delivery.dispatch.enabled=false"
		})
@Import(DeliveryDatabaseReadinessTests.UnavailableDatabaseConfiguration.class)
class DeliveryDatabaseReadinessTests extends AbstractMongoIntegrationTest {

	@DynamicPropertySource
	static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@Value("${local.server.port}")
	private int port;

	@Test
	void readinessIsDownWhenPostgresCannotBeReached() throws Exception {
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create(
						"http://localhost:" + port + "/actuator/health/readiness"))
						.GET()
						.build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.body()).contains("\"status\":\"DOWN\"");
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class UnavailableDatabaseConfiguration {

		@Bean
		@Primary
		DataSource unavailableDataSource() {
			DriverManagerDataSource dataSource = new DriverManagerDataSource();
			dataSource.setDriverClassName("org.postgresql.Driver");
			dataSource.setUrl("jdbc:postgresql://127.0.0.1:1/unavailable");
			dataSource.setUsername("unavailable");
			dataSource.setPassword("unavailable");
			return dataSource;
		}
	}
}
