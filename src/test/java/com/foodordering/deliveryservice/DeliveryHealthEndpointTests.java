package com.foodordering.deliveryservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"spring.rabbitmq.listener.simple.auto-startup=false",
				"delivery.dispatch.enabled=false"
		})
class DeliveryHealthEndpointTests extends AbstractMongoIntegrationTest {

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@Value("${local.server.port}")
	private int port;

	@Autowired
	private DeliveryRequestedListener deliveryRequestedListener;

	@Test
	void livenessAndReadinessEndpointsReportUp() throws Exception {
		HttpClient client = HttpClient.newHttpClient();

		for (String probe : new String[] { "liveness", "readiness" }) {
			HttpRequest request = HttpRequest.newBuilder(
					URI.create("http://localhost:" + port + "/actuator/health/" + probe))
					.GET()
					.build();
			HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.body()).contains("\"status\":\"UP\"");
		}
	}

	@Test
	void prometheusEndpointReportsOutcomesAndAggregateStatesWithoutEntityIdentifiers() throws Exception {
		String orderId = UUID.randomUUID().toString();
		String eventId = UUID.randomUUID().toString();
		String body = """
				{
				  "eventVersion": 1,
				  "eventId": "%s",
				  "eventType": "DeliveryRequested",
				  "orderId": "%s",
				  "requestedAt": "2026-12-09T10:00:00Z",
				  "deliveryAddress": {
				    "city": "Beograd",
				    "streetName": "Teslina",
				    "houseNumber": 17
				  }
				}
				""".formatted(eventId, orderId);
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(421L);
		Channel channel = mock(Channel.class);
		deliveryRequestedListener.receive(
				new Message(body.getBytes(StandardCharsets.UTF_8), properties),
				channel);
		verify(channel).basicAck(421L, false);

		HttpResponse<String> response = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus"))
						.GET()
						.build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body())
				.contains("delivery_event_intake_total{outcome=\"accepted\"}")
				.contains("delivery_event_processing_seconds_count")
				.contains("delivery_delivery_state{state=\"PENDING\"}")
				.contains("delivery_driver_state{state=\"RED\"}")
				.contains("delivery_assignment_work{state=\"PENDING\"}")
				.doesNotContain(orderId)
				.doesNotContain("driver-01")
				.doesNotContain("assignment-");
	}
}
