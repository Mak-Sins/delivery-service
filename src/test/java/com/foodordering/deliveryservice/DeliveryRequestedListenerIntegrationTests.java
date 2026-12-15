package com.foodordering.deliveryservice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import com.foodordering.deliveryservice.config.DeliveryProperties;
import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.messaging.ConfirmedRabbitPublisher;
import com.foodordering.deliveryservice.messaging.DeliveryRequestedEventDecoder;
import com.foodordering.deliveryservice.messaging.DeliveryRequestedListener;
import com.foodordering.deliveryservice.messaging.InvalidDeliveryRequestedEventException;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.foodordering.deliveryservice.service.DeliveryRequestPersistenceService;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@Testcontainers
@SpringBootTest(properties = {
		"spring.rabbitmq.listener.simple.auto-startup=false",
		"delivery.dispatch.enabled=false"
})
class DeliveryRequestedListenerIntegrationTests extends AbstractPostgresIntegrationTest {

	private static final String RABBITMQ_USER = "delivery-test";
	private static final String RABBITMQ_PASSWORD = "delivery-test";
	private static final String ORDER_ID = "123e4567-e89b-12d3-a456-426614174000";

	@Container
	private static final GenericContainer<?> RABBITMQ = new GenericContainer<>(
			DockerImageName.parse("rabbitmq:4-management"))
			.withEnv("RABBITMQ_DEFAULT_USER", RABBITMQ_USER)
			.withEnv("RABBITMQ_DEFAULT_PASS", RABBITMQ_PASSWORD)
			.withExposedPorts(5672)
			.waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

	@Autowired
	private DeliveryRequestedListener listener;

	@Autowired
	private DeliveryRequestedEventDecoder decoder;

	@Autowired
	private ConfirmedRabbitPublisher publisher;

	@Autowired
	private DeliveryProperties properties;

	@Autowired
	private DeliveryMetrics metrics;

	@Autowired
	private DeliveryJdbcRepository repository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private RabbitTemplate rabbitTemplate;

	@Autowired
	private RabbitAdmin rabbitAdmin;

	@Autowired
	private Declarables deliveryTopology;

	@DynamicPropertySource
	public static void configureServices(DynamicPropertyRegistry registry) {
		registry.add("delivery.rabbitmq.host", RABBITMQ::getHost);
		registry.add("delivery.rabbitmq.port", RABBITMQ::getFirstMappedPort);
		registry.add("delivery.rabbitmq.username", () -> RABBITMQ_USER);
		registry.add("delivery.rabbitmq.password", () -> RABBITMQ_PASSWORD);
	}

	@BeforeEach
	void clearTestData() {
		DeliveryProperties.Topology topology = properties.rabbitmq().topology();
		rabbitAdmin.purgeQueue(topology.inputQueue(), true);
		rabbitAdmin.purgeQueue(topology.deadLetterQueue(), true);
		DeliveryTestData.clearWorkflowData(jdbcTemplate);
	}

	@Test
	void declaresDurableQueuesAndRoutesDeliveryRequests() {
		assertThat(deliveryTopology.getDeclarables().stream()
				.filter(org.springframework.amqp.core.Queue.class::isInstance)
				.map(org.springframework.amqp.core.Queue.class::cast))
				.hasSize(2)
				.allMatch(org.springframework.amqp.core.Queue::isDurable);

		DeliveryProperties.Topology topology = properties.rabbitmq().topology();
		assertThat(rabbitAdmin.getQueueProperties(topology.inputQueue())).isNotNull();
		assertThat(rabbitAdmin.getQueueProperties(topology.deadLetterQueue())).isNotNull();

		rabbitTemplate.send(
				topology.inputExchange(),
				topology.inputRoutingKey(),
				jsonMessage(validEvent()));

		Message queued = rabbitTemplate.receive(topology.inputQueue(), 1000);
		assertThat(queued).isNotNull();
		assertThat(queued.getBody()).isEqualTo(validEvent().getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void persistsValidEventBeforeAcknowledgingIt() throws Exception {
		Channel channel = mock(Channel.class);
		Message message = message(validEvent(), 41L);
		doAnswer(invocation -> {
			DeliveryDocument persisted = repository.findDeliveryByOrderId(ORDER_ID);
			assertThat(persisted).isNotNull();
			assertThat(persisted.status()).isEqualTo(DeliveryStatus.PENDING);
			return null;
		}).when(channel).basicAck(41L, false);

		listener.receive(message, channel);

		verify(channel).basicAck(41L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void acknowledgesRedeliveryOfTheSameEventWithoutCreatingAnotherDelivery() throws Exception {
		listener.receive(message(validEvent(), 44L), mock(Channel.class));

		Channel duplicateChannel = mock(Channel.class);
		doAnswer(invocation -> {
			assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
			return null;
		}).when(duplicateChannel).basicAck(45L, false);

		listener.receive(message(validEvent(), 45L), duplicateChannel);

		verify(duplicateChannel).basicAck(45L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void acknowledgesRedeliveryWithSubMillisecondTimestampPrecision() throws Exception {
		String event = validEvent().replace(
				"2026-12-08T12:00:00Z",
				"2026-12-08T12:00:00.123456789Z");
		listener.receive(message(event, 441L), mock(Channel.class));

		Channel duplicateChannel = mock(Channel.class);
		listener.receive(message(event, 442L), duplicateChannel);

		verify(duplicateChannel).basicAck(442L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void acknowledgesEquivalentOrderRedeliveryWithANewEventId() throws Exception {
		listener.receive(message(validEvent(), 46L), mock(Channel.class));
		String equivalentEvent = validEvent().replace(
				"123e4567-e89b-12d3-a456-426614174001",
				"123e4567-e89b-12d3-a456-426614174002");

		Channel duplicateChannel = mock(Channel.class);
		doAnswer(invocation -> {
			assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
			return null;
		}).when(duplicateChannel).basicAck(47L, false);

		listener.receive(message(equivalentEvent, 47L), duplicateChannel);

		verify(duplicateChannel).basicAck(47L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void deadLettersOrderIdReusedWithDifferentAddress() throws Exception {
		listener.receive(message(validEvent(), 48L), mock(Channel.class));
		String conflictingEvent = validEvent()
				.replace(
						"123e4567-e89b-12d3-a456-426614174001",
						"123e4567-e89b-12d3-a456-426614174002")
				.replace(
						"\"streetName\": \"Teslina\"",
						"\"streetName\": \"Nigrutinova\"");

		Channel conflictChannel = mock(Channel.class);
		assertDeadLetterOnAcknowledgment(
				conflictChannel,
				49L,
				conflictingEvent,
				"CONFLICTING_ORDER_ID");

		listener.receive(message(conflictingEvent, 49L), conflictChannel);

		verify(conflictChannel).basicAck(49L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void deadLettersEventIdReusedForAnotherOrder() throws Exception {
		listener.receive(message(validEvent(), 50L), mock(Channel.class));
		String conflictingEvent = validEvent().replace(
				ORDER_ID,
				"123e4567-e89b-12d3-a456-426614174003");

		Channel conflictChannel = mock(Channel.class);
		assertDeadLetterOnAcknowledgment(
				conflictChannel,
				51L,
				conflictingEvent,
				"CONFLICTING_EVENT_ID");

		listener.receive(message(conflictingEvent, 51L), conflictChannel);

		verify(conflictChannel).basicAck(51L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isEqualTo(1);
	}

	@Test
	void rejectsUnsupportedEventVersionWithStableReason() {
		String unsupportedVersion = validEvent().replace("\"eventVersion\": 1", "\"eventVersion\": 2");

		assertThatThrownBy(() -> decoder.decode(unsupportedVersion.getBytes(StandardCharsets.UTF_8)))
				.isInstanceOfSatisfying(
						InvalidDeliveryRequestedEventException.class,
						exception -> assertThat(exception.reasonCode()).isEqualTo("UNSUPPORTED_EVENT_VERSION"));
	}

	@Test
	void decodesCanonicalPlatformDeliveryRequestedFixture() throws IOException {
		Path fixture = deliveryEventFixturesDirectory()
				.resolve("valid")
				.resolve("delivery-requested.json");
		assertThat(Files.isRegularFile(fixture))
				.as("canonical platform fixture at %s", fixture.toAbsolutePath())
				.isTrue();

		var event = decoder.decode(Files.readAllBytes(fixture));

		assertThat(event.eventVersion()).isEqualTo(1);
		assertThat(event.eventType()).isEqualTo("DeliveryRequested");
		assertThat(event.eventId()).isEqualTo("11111111-1111-4111-8111-111111111113");
		assertThat(event.orderId()).isEqualTo("11111111-1111-4111-8111-111111111112");
		assertThat(event.deliveryAddress().city()).isEqualTo("Beograd");
		assertThat(event.deliveryAddress().streetName()).isEqualTo("Teslina");
		assertThat(event.deliveryAddress().houseNumber()).isEqualTo(10);
	}

	@Test
	void rejectsEveryCanonicalPlatformInvalidDeliveryRequestedFixture() throws IOException {
		Path invalidFixturesDirectory = deliveryEventFixturesDirectory().resolve("invalid");
		assertThat(Files.isDirectory(invalidFixturesDirectory))
				.as("canonical platform invalid fixtures at %s", invalidFixturesDirectory.toAbsolutePath())
				.isTrue();

		List<Path> fixtures;
		try (Stream<Path> files = Files.list(invalidFixturesDirectory)) {
			fixtures = files.filter(Files::isRegularFile)
					.filter(path -> path.getFileName().toString().endsWith(".json"))
					.sorted()
					.toList();
		}
		assertThat(fixtures).isNotEmpty();

		for (Path fixture : fixtures) {
			assertThatThrownBy(() -> decoder.decode(Files.readAllBytes(fixture)))
					.as("canonical invalid fixture %s", fixture.getFileName())
					.isInstanceOf(InvalidDeliveryRequestedEventException.class);
		}
	}

	@Test
	void deadLettersInvalidEventWithStableReasonAndAcknowledgesAfterConfirmedPublish() throws Exception {
		String invalidEvent = validEvent().replace("\"houseNumber\": 17", "\"houseNumber\": 51");
		Channel channel = mock(Channel.class);
		Message message = message(invalidEvent, 42L);
		DeliveryProperties.Topology topology = properties.rabbitmq().topology();

		doAnswer(invocation -> {
			GetResponse deadLetter = rabbitTemplate.execute(
					rabbitChannel -> rabbitChannel.basicGet(topology.deadLetterQueue(), true));
			assertThat(deadLetter).isNotNull();
			assertThat(deadLetter.getBody()).isEqualTo(invalidEvent.getBytes(StandardCharsets.UTF_8));
			assertThat(deadLetter.getProps().getHeaders().get("x-failure-reason").toString())
					.isEqualTo("INVALID_DELIVERY_ADDRESS");
			assertThat(deadLetter.getProps().getDeliveryMode()).isEqualTo(2);
			return null;
		}).when(channel).basicAck(42L, false);

		listener.receive(message, channel);

		verify(channel).basicAck(42L, false);
		assertThat(DeliveryTestData.deliveryCount(jdbcTemplate)).isZero();
	}

	@Test
	void requeuesWhenMongoPersistenceFailsWithoutAcknowledging() throws Exception {
		DeliveryRequestPersistenceService failingService = mock(DeliveryRequestPersistenceService.class);
		doThrow(new DataAccessResourceFailureException("PostgreSQL unavailable"))
				.when(failingService)
				.persist(any());
		DeliveryRequestedListener failingListener = new DeliveryRequestedListener(
				decoder,
				failingService,
				mock(DeliveryAssignmentService.class),
				publisher,
				properties,
				metrics);
		Channel channel = mock(Channel.class);

		failingListener.receive(message(validEvent(), 43L), channel);

		verify(channel).basicNack(43L, false, true);
		verify(channel, never()).basicAck(anyLong(), anyBoolean());
		assertThat(rabbitTemplate.receive(properties.rabbitmq().topology().deadLetterQueue(), 100))
				.isNull();
	}

	private static Message jsonMessage(String body) {
		MessageProperties messageProperties = new MessageProperties();
		messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
		messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		return new Message(body.getBytes(StandardCharsets.UTF_8), messageProperties);
	}

	private static Message message(String body, long deliveryTag) {
		MessageProperties messageProperties = new MessageProperties();
		messageProperties.setDeliveryTag(deliveryTag);
		messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		return new Message(body.getBytes(StandardCharsets.UTF_8), messageProperties);
	}

	private static Path deliveryEventFixturesDirectory() {
		String configuredContractsDirectory = System.getProperty("platform.contracts.dir");
		Path contractsDirectory = configuredContractsDirectory == null
						|| configuredContractsDirectory.isBlank()
				? Path.of("..", "food-ordering-platform", "contracts")
				: Path.of(configuredContractsDirectory);
		return contractsDirectory.resolve("fixtures").resolve("delivery-requested-v1");
	}

	private void assertDeadLetterOnAcknowledgment(
			Channel channel, long deliveryTag, String expectedBody, String expectedReason) throws Exception {
		DeliveryProperties.Topology topology = properties.rabbitmq().topology();
		doAnswer(invocation -> {
			GetResponse deadLetter = rabbitTemplate.execute(
					rabbitChannel -> rabbitChannel.basicGet(topology.deadLetterQueue(), true));
			assertThat(deadLetter).isNotNull();
			assertThat(deadLetter.getBody()).isEqualTo(expectedBody.getBytes(StandardCharsets.UTF_8));
			assertThat(deadLetter.getProps().getHeaders().get("x-failure-reason").toString())
					.isEqualTo(expectedReason);
			assertThat(deadLetter.getProps().getDeliveryMode()).isEqualTo(2);
			return null;
		}).when(channel).basicAck(deliveryTag, false);
	}

	private static String validEvent() {
		return """
				{
				  "eventVersion": 1,
				  "eventId": "123e4567-e89b-12d3-a456-426614174001",
				  "eventType": "DeliveryRequested",
				  "orderId": "%s",
				  "requestedAt": "2026-12-08T12:00:00Z",
				  "deliveryAddress": {
				    "city": "Beograd",
				    "streetName": "Teslina",
				    "houseNumber": 17
				  }
				}
				""".formatted(ORDER_ID);
	}
}
