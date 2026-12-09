package com.foodordering.deliveryservice;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;
import com.foodordering.deliveryservice.service.SimulatorAssignmentRequest;
import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.ObjectMapper;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.MeterRegistry;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=true",
		"delivery.dispatch.worker-concurrency=1",
		"delivery.timeouts.connect-millis=250",
		"delivery.timeouts.response-millis=2000",
		"delivery.retry.max-attempts=2",
		"delivery.retry.initial-backoff-millis=50",
		"delivery.retry.max-backoff-millis=50"
})
class SimulatorDispatchIntegrationTests extends AbstractMongoIntegrationTest {

	private static final AtomicReference<RequestRecorder> ACTIVE_RECORDER = new AtomicReference<>();
	private static final ExecutorService HTTP_EXECUTOR = Executors.newCachedThreadPool();
	private static final HttpServer HTTP_SERVER = startServer();

	@Autowired
	private DeliveryRequestedListener listener;

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private MeterRegistry meterRegistry;

	private RequestRecorder recorder;

	@DynamicPropertySource
	public static void configureServices(DynamicPropertyRegistry registry) {
		registry.add("delivery.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("spring.mongodb.uri", MONGODB::getReplicaSetUrl);
		registry.add("delivery.simulator.base-url", SimulatorDispatchIntegrationTests::simulatorBaseUrl);
	}

	@BeforeEach
	void resetDispatchData() {
		recorder = new RequestRecorder(true, 202);
		ACTIVE_RECORDER.set(recorder);
		mongoTemplate.remove(new Query(), DeliveryDocument.class);
		mongoTemplate.remove(new Query(), SimulatorDispatchDocument.class);
		Instant now = Instant.now();
		mongoTemplate.updateMulti(
				new Query(),
				new Update()
						.set("state", DriverState.RED)
						.set("stateVersion", 0L)
						.set("stateChangedAt", now)
						.set("nextTransitionAt", now.plusSeconds(30))
						.unset("activeAssignmentId"),
				DriverDocument.class);
	}

	@AfterAll
	static void stopHttpServer() {
		HTTP_SERVER.stop(0);
		HTTP_EXECUTOR.shutdownNow();
	}

	@Test
	void retriesTimedOutAssignmentWithSameIdsAndDeadlineAfterAcknowledgingRabbitMessage() throws Exception {
		setDriverGreen();

		Channel channel = mock(Channel.class);
		long startedAt = System.nanoTime();
		listener.receive(deliveryRequestMessage(93L), channel);
		Duration receiveDuration = Duration.ofNanos(System.nanoTime() - startedAt);

		verify(channel).basicAck(93L, false);
		assertThat(receiveDuration).isLessThan(Duration.ofSeconds(1));
		DeliveryDocument delivery = mongoTemplate.findAll(DeliveryDocument.class).get(0);
		try {
			assertThat(recorder.firstRequest.await(5, TimeUnit.SECONDS)).isTrue();
			assertThat(awaitPendingRetry(delivery.assignmentId())).isNotNull();
			assertThat(recorder.secondRequest.await(5, TimeUnit.SECONDS)).isTrue();
		} finally {
			recorder.releaseFirstResponse.countDown();
		}

		SimulatorDispatchDocument dispatched = awaitDispatchedWork(delivery.assignmentId());
		assertThat(dispatched).isNotNull();
		assertThat(dispatched.status()).isEqualTo(SimulatorDispatchStatus.DISPATCHED);
		assertThat(dispatched.attemptCount()).isEqualTo(2);
		assertThat(dispatched.id()).isEqualTo(delivery.assignmentId());
		assertThat(dispatched.completionDueAt()).isEqualTo(delivery.completionDueAt());

		String firstBody = recorder.requests.poll(1, TimeUnit.SECONDS);
		String secondBody = recorder.requests.poll(1, TimeUnit.SECONDS);
		assertThat(firstBody).isNotNull();
		assertThat(secondBody).isEqualTo(firstBody);
		assertThat(objectMapper.readValue(firstBody, SimulatorAssignmentRequest.class))
				.isEqualTo(new SimulatorAssignmentRequest(
						delivery.assignmentId(),
						delivery.orderId(),
						delivery.assignedDriverId(),
						delivery.completionDueAt()));
		assertThat(meterRegistry.get("delivery.simulator.dispatch")
						.tag("outcome", "accepted")
						.counter()
						.count())
				.isGreaterThan(0);
		assertThat(meterRegistry.get("delivery.simulator.http").timer().count()).isGreaterThanOrEqualTo(2);
	}

	@Test
	void retainsExhaustedDispatchWorkWithoutCompletingTheDelivery() throws Exception {
		recorder = new RequestRecorder(false, 503);
		ACTIVE_RECORDER.set(recorder);
		setDriverGreen();

		Channel channel = mock(Channel.class);
		listener.receive(deliveryRequestMessage(94L), channel);
		verify(channel).basicAck(94L, false);

		DeliveryDocument delivery = mongoTemplate.findAll(DeliveryDocument.class).get(0);
		assertThat(recorder.secondRequest.await(5, TimeUnit.SECONDS)).isTrue();
		SimulatorDispatchDocument exhausted = awaitWorkStatus(
				delivery.assignmentId(),
				SimulatorDispatchStatus.EXHAUSTED);

		assertThat(exhausted).isNotNull();
		assertThat(exhausted.attemptCount()).isEqualTo(2);
		assertThat(exhausted.lastError()).isEqualTo("HTTP_STATUS_503");
		assertThat(delivery.status()).isEqualTo(DeliveryStatus.ASSIGNED);
		assertThat(meterRegistry.get("delivery.simulator.dispatch")
						.tag("outcome", "rejected")
						.counter()
						.count())
				.isGreaterThanOrEqualTo(2);
	}

	private SimulatorDispatchDocument awaitDispatchedWork(String assignmentId) throws InterruptedException {
		return awaitWorkStatus(assignmentId, SimulatorDispatchStatus.DISPATCHED);
	}

	private SimulatorDispatchDocument awaitWorkStatus(String assignmentId, SimulatorDispatchStatus status)
			throws InterruptedException {
		long timeoutAt = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		SimulatorDispatchDocument work = null;
		while (System.nanoTime() < timeoutAt) {
			work = mongoTemplate.findById(assignmentId, SimulatorDispatchDocument.class);
			if (work != null && work.status() == status) {
				return work;
			}
			Thread.sleep(25);
		}
		return work;
	}

	private SimulatorDispatchDocument awaitPendingRetry(String assignmentId) throws InterruptedException {
		long timeoutAt = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		SimulatorDispatchDocument work = null;
		while (System.nanoTime() < timeoutAt) {
			work = mongoTemplate.findById(assignmentId, SimulatorDispatchDocument.class);
			if (work != null
					&& work.status() == SimulatorDispatchStatus.PENDING
					&& work.attemptCount() == 1) {
				return work;
			}
			Thread.sleep(10);
		}
		return work != null && work.status() == SimulatorDispatchStatus.PENDING ? work : null;
	}

	private void setDriverGreen() {
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is("driver-01")),
				new Update()
						.set("state", DriverState.GREEN)
						.set("stateVersion", 3L)
						.set("stateChangedAt", Instant.now())
						.unset("nextTransitionAt"),
				DriverDocument.class);
	}

	private static HttpServer startServer() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.setExecutor(HTTP_EXECUTOR);
			server.createContext("/internal/v1/assignments", SimulatorDispatchIntegrationTests::handleRequest);
			server.start();
			return server;
		} catch (IOException exception) {
			throw new ExceptionInInitializerError(exception);
		}
	}

	private static void handleRequest(HttpExchange exchange) throws IOException {
		RequestRecorder currentRecorder = ACTIVE_RECORDER.get();
		if (currentRecorder == null) {
			exchange.sendResponseHeaders(503, -1);
			exchange.close();
			return;
		}

		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		currentRecorder.requests.add(body);
		int attempt = currentRecorder.attempts.incrementAndGet();
		if (attempt == 1) {
			currentRecorder.firstRequest.countDown();
			if (currentRecorder.delayFirstResponse) {
				try {
					if (!currentRecorder.releaseFirstResponse.await(5, TimeUnit.SECONDS)) {
						sendResponse(exchange, 503);
						return;
					}
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					sendResponse(exchange, 503);
					return;
				}
			}
		} else if (attempt == 2) {
			currentRecorder.secondRequest.countDown();
		}
		sendResponse(exchange, currentRecorder.responseStatus);
	}

	private static void sendResponse(HttpExchange exchange, int statusCode) throws IOException {
		try {
			exchange.sendResponseHeaders(statusCode, -1);
		} catch (IOException ignored) {
			// A timed-out client may already have closed the connection.
		} finally {
			exchange.close();
		}
	}

	private static String simulatorBaseUrl() {
		return "http://127.0.0.1:" + HTTP_SERVER.getAddress().getPort();
	}

	private static Message deliveryRequestMessage(long deliveryTag) {
		String orderId = "123e4567-e89b-12d3-a456-426614174093";
		String body = """
				{
				  "eventVersion": 1,
				  "eventId": "123e4567-e89b-12d3-a456-426614174094",
				  "eventType": "DeliveryRequested",
				  "orderId": "%s",
				  "requestedAt": "2026-12-08T10:00:00Z",
				  "deliveryAddress": {
				    "city": "Beograd",
				    "streetName": "Teslina",
				    "houseNumber": 10
				  }
				}
				""".formatted(orderId);
		MessageProperties properties = new MessageProperties();
		properties.setDeliveryTag(deliveryTag);
		return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
	}

	private static final class RequestRecorder {
		private final boolean delayFirstResponse;
		private final int responseStatus;
		private final AtomicInteger attempts = new AtomicInteger();
		private final LinkedBlockingQueue<String> requests = new LinkedBlockingQueue<>();
		private final CountDownLatch firstRequest = new CountDownLatch(1);
		private final CountDownLatch secondRequest = new CountDownLatch(1);
		private final CountDownLatch releaseFirstResponse = new CountDownLatch(1);

		private RequestRecorder(boolean delayFirstResponse, int responseStatus) {
			this.delayFirstResponse = delayFirstResponse;
			this.responseStatus = responseStatus;
		}
	}
}
