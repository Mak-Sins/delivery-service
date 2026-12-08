package com.foodordering.deliveryservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DeliveryHealthEndpointTests {

	@Value("${local.server.port}")
	private int port;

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
}
