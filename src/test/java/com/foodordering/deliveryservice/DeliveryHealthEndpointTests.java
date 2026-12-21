package com.foodordering.deliveryservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;
import com.foodordering.deliveryservice.observability.DeliveryMetrics;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"spring.rabbitmq.listener.simple.auto-startup=false",
				"delivery.dispatch.enabled=false"
		})
class DeliveryHealthEndpointTests extends AbstractPostgresIntegrationTest {

	@Value("${local.server.port}")
	private int port;

	@Autowired
	private DeliveryRequestedListener deliveryRequestedListener;

	@Autowired
	private DeliveryMetrics deliveryMetrics;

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
		deliveryMetrics.recordCompletedDelivery();
		deliveryMetrics.recordDeliveryDuration(Duration.ofSeconds(30));
		deliveryMetrics.recordWaitingTime(Duration.ofSeconds(5));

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
				.contains("driver_selection_duration_seconds_bucket")
				.contains("driver_selection_duration_seconds_count")
				.contains("driver_selection_duration_seconds_sum")
				.contains("delivery_assignment_duration_seconds_bucket")
				.contains("delivery_assignment_duration_seconds_count")
				.contains("delivery_assignment_duration_seconds_sum")
				.contains("db_query_duration_seconds_bucket")
				.contains("db_query_duration_seconds_count")
				.contains("db_query_duration_seconds_sum")
				.contains("deliveries_completed_total")
				.contains("delivery_duration_seconds_bucket")
				.contains("delivery_duration_seconds_count")
				.contains("delivery_duration_seconds_sum")
				.contains("delivery_waiting_time_seconds_bucket")
				.contains("delivery_waiting_time_seconds_count")
				.contains("delivery_waiting_time_seconds_sum")
				.contains("driver_selection_duration_seconds_bucket{outcome=\"no_available_driver\"")
				.contains("delivery_assignment_duration_seconds_bucket{outcome=\"no_available_driver\"")
				.contains("db_query_duration_seconds_bucket{operation=\"find_pending_delivery\",outcome=\"success\"")
				.contains("hikaricp_connections_pending{")
				.doesNotContain(orderId)
				.doesNotContain("driver-01")
				.doesNotContain("assignment-");
		assertThat(response.body().lines())
				.filteredOn(line -> line.startsWith("hikaricp_connections_pending{"))
				.hasSize(1);
	}
}
