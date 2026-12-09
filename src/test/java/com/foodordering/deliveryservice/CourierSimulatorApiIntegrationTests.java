package com.foodordering.deliveryservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.DriverTransitionDocument;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"spring.rabbitmq.listener.simple.auto-startup=false",
				"delivery.dispatch.enabled=false"
		})
class CourierSimulatorApiIntegrationTests extends AbstractMongoIntegrationTest {

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@Value("${local.server.port}")
	private int port;

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private ObjectMapper objectMapper;

	@DynamicPropertySource
	public static void configureMongo(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
	}

	@BeforeEach
	void resetSimulatorData() {
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		Instant now = Instant.now();
		mongoTemplate.updateMulti(
				new Query(),
				new Update()
						.set("state", DriverState.RED)
						.set("stateVersion", 0L)
						.set("stateChangedAt", now)
						.unset("nextTransitionAt")
						.unset("activeAssignmentId"),
				DriverDocument.class);
		mongoTemplate.remove(new Query(), DriverTransitionDocument.class);
	}

	@Test
	void snapshotRecoversDriverAndActiveAssignmentStateIncludingElapsedDeadlines() throws Exception {
		Instant elapsedDeadline = Instant.now().minusSeconds(15).truncatedTo(ChronoUnit.MILLIS);
		setDriver("driver-01", DriverState.YELLOW, 9, elapsedDeadline, "assignment-snapshot");
		mongoTemplate.insert(new DeliveryDocument(
				null,
				"order-snapshot",
				"event-snapshot",
				"assignment-snapshot",
				new DeliveryAddress("Beograd", "Teslina", 10),
				DeliveryStatus.ASSIGNED,
				Instant.now().minusSeconds(60),
				Instant.now().minusSeconds(30),
				"driver-01",
				elapsedDeadline,
				null,
				null));

		HttpResponse<String> response = send("GET", "/internal/v1/courier/snapshot", null);

		assertThat(response.statusCode()).isEqualTo(200);
		JsonNode snapshot = objectMapper.readTree(response.body());
		JsonNode driver = findBy(snapshot.path("drivers"), "driverId", "driver-01");
		assertThat(driver.path("state").asText()).isEqualTo("YELLOW");
		assertThat(driver.path("stateVersion").asLong()).isEqualTo(9);
		assertThat(driver.path("activeAssignmentId").asText()).isEqualTo("assignment-snapshot");
		assertThat(Instant.parse(driver.path("nextTransitionAt").asText())).isEqualTo(elapsedDeadline);

		JsonNode assignments = snapshot.path("activeAssignments");
		assertThat(assignments).hasSize(1);
		assertThat(assignments.get(0).path("assignmentId").asText()).isEqualTo("assignment-snapshot");
		assertThat(assignments.get(0).path("orderId").asText()).isEqualTo("order-snapshot");
		assertThat(assignments.get(0).path("driverId").asText()).isEqualTo("driver-01");
		assertThat(Instant.parse(assignments.get(0).path("completionDueAt").asText())).isEqualTo(elapsedDeadline);
	}

	@Test
	void transitionAndDeadlineEndpointsEnforceVersionsAndIdempotency() throws Exception {
		Instant occurredAt = Instant.now().minusSeconds(20).truncatedTo(ChronoUnit.MILLIS);
		Instant transitionDeadline = Instant.now().minusSeconds(10).truncatedTo(ChronoUnit.MILLIS);
		String transition = objectMapper.writeValueAsString(new TransitionBody(
				"transition-api-01",
				DriverState.RED,
				0,
				DriverState.GREEN,
				occurredAt,
				transitionDeadline));

		assertCommand(send("POST", "/internal/v1/drivers/driver-01/transitions", transition), 200, "APPLIED");
		assertCommand(send("POST", "/internal/v1/drivers/driver-01/transitions", transition), 200, "IDEMPOTENT_REPLAY");

		String conflictingTransition = objectMapper.writeValueAsString(new TransitionBody(
				"transition-api-01",
				DriverState.RED,
				0,
				DriverState.GREEN,
				occurredAt,
				transitionDeadline.plusSeconds(1)));
		assertCommand(
				send("POST", "/internal/v1/drivers/driver-01/transitions", conflictingTransition),
				409,
				"CONFLICTING_REPLAY");

		String staleTransition = objectMapper.writeValueAsString(new TransitionBody(
				"transition-api-stale",
				DriverState.RED,
				0,
				DriverState.RED,
				occurredAt,
				null));
		assertCommand(
				send("POST", "/internal/v1/drivers/driver-01/transitions", staleTransition),
				409,
				"STALE");

		String incorrectPriorState = objectMapper.writeValueAsString(new TransitionBody(
				"transition-api-wrong-prior",
				DriverState.GREEN,
				0,
				DriverState.RED,
				occurredAt,
				null));
		assertCommand(
				send("POST", "/internal/v1/drivers/driver-02/transitions", incorrectPriorState),
				409,
				"STALE");

		Instant scheduledDeadline = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
		String deadline = objectMapper.writeValueAsString(new DeadlineBody(0, scheduledDeadline));
		assertCommand(
				send("PUT", "/internal/v1/drivers/driver-02/simulation-deadline", deadline),
				200,
				"SCHEDULED");
		assertCommand(
				send("PUT", "/internal/v1/drivers/driver-02/simulation-deadline", deadline),
				200,
				"IDEMPOTENT_REPLAY");
		assertCommand(
				send(
						"PUT",
						"/internal/v1/drivers/driver-02/simulation-deadline",
						objectMapper.writeValueAsString(new DeadlineBody(0, scheduledDeadline.plusSeconds(1)))),
				200,
				"SCHEDULED");

		JsonNode snapshot = objectMapper.readTree(
				send("GET", "/internal/v1/courier/snapshot", null).body());
		assertThat(Instant.parse(findBy(snapshot.path("drivers"), "driverId", "driver-01")
						.path("nextTransitionAt").asText()))
				.isEqualTo(transitionDeadline);
		assertThat(Instant.parse(findBy(snapshot.path("drivers"), "driverId", "driver-02")
						.path("nextTransitionAt").asText()))
				.isEqualTo(scheduledDeadline.plusSeconds(1));
	}

	@Test
	void completionEndpointPersistsAndDeduplicatesSimulatorCallback() throws Exception {
		Instant completedAt = Instant.now().minusSeconds(12).truncatedTo(ChronoUnit.MILLIS);
		setDriver("driver-03", DriverState.YELLOW, 6, null, "assignment-complete-api");
		mongoTemplate.insert(new DeliveryDocument(
				null,
				"order-complete-api",
				"event-complete-api",
				"assignment-complete-api",
				new DeliveryAddress("Beograd", "Knez Mihailova", 5),
				DeliveryStatus.ASSIGNED,
				Instant.now().minusSeconds(90),
				Instant.now().minusSeconds(60),
				"driver-03",
				Instant.now().plusSeconds(120),
				null,
				null));
		String body = objectMapper.writeValueAsString(new CompletionBody("completion-event-01", completedAt));

		assertCommand(
				send("POST", "/internal/v1/assignments/assignment-complete-api/complete", body),
				200,
				"COMPLETED");
		assertCommand(
				send("POST", "/internal/v1/assignments/assignment-complete-api/complete", body),
				200,
				"ALREADY_COMPLETED");
		assertCommand(
				send(
						"POST",
						"/internal/v1/assignments/assignment-complete-api/complete",
						objectMapper.writeValueAsString(new CompletionBody("completion-event-conflict", completedAt))),
				409,
				"CONFLICTING_REPLAY");

		DeliveryDocument completed = mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is("order-complete-api")),
				DeliveryDocument.class);
		assertThat(completed.status()).isEqualTo(DeliveryStatus.COMPLETED);
		assertThat(completed.completionEventId()).isEqualTo("completion-event-01");
		assertThat(completed.completedAt()).isEqualTo(completedAt);
		DriverDocument driver = mongoTemplate.findById("driver-03", DriverDocument.class);
		assertThat(driver.state()).isEqualTo(DriverState.GREEN);
		assertThat(driver.stateVersion()).isEqualTo(7);
	}

	private HttpResponse<String> send(String method, String path, String body) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
		if (body == null) {
			builder.GET();
		} else {
			builder.header("Content-Type", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(body));
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void assertCommand(HttpResponse<String> response, int status, String outcome) throws Exception {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(objectMapper.readTree(response.body()).path("outcome").asText()).isEqualTo(outcome);
	}

	private static JsonNode findBy(JsonNode items, String field, String value) {
		for (JsonNode item : items) {
			if (item.path(field).asText().equals(value)) {
				return item;
			}
		}
		throw new AssertionError("Could not find " + field + " " + value);
	}

	private void setDriver(
			String driverId,
			DriverState state,
			long stateVersion,
			Instant nextTransitionAt,
			String activeAssignmentId) {
		Update update = new Update()
				.set("state", state)
				.set("stateVersion", stateVersion)
				.set("stateChangedAt", Instant.now())
				.set("activeAssignmentId", activeAssignmentId);
		if (nextTransitionAt == null) {
			update.unset("nextTransitionAt");
		} else {
			update.set("nextTransitionAt", nextTransitionAt);
		}
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(driverId)),
				update,
				DriverDocument.class);
	}

	private record TransitionBody(
			String transitionId,
			DriverState expectedState,
			long expectedStateVersion,
			DriverState targetState,
			Instant occurredAt,
			Instant nextTransitionAt) {
	}

	private record DeadlineBody(long expectedStateVersion, Instant deadline) {
	}

	private record CompletionBody(String completionEventId, Instant completedAt) {
	}
}
