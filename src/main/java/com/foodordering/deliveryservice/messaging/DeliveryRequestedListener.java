package com.foodordering.deliveryservice.messaging;

import java.io.IOException;

import com.foodordering.deliveryservice.config.DeliveryProperties;
import com.foodordering.deliveryservice.observability.DeliveryMetrics;
import com.foodordering.deliveryservice.observability.DeliveryMetrics.EventOutcome;
import com.foodordering.deliveryservice.service.ConflictingDeliveryRequestException;
import com.foodordering.deliveryservice.service.DeliveryAssignmentService;
import com.foodordering.deliveryservice.service.DeliveryRequestPersistenceService;
import com.rabbitmq.client.Channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.MessagePropertiesBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
public class DeliveryRequestedListener {

	private static final Logger LOGGER = LoggerFactory.getLogger(DeliveryRequestedListener.class);
	private static final String FAILURE_REASON_HEADER = "x-failure-reason";

	private final DeliveryRequestedEventDecoder decoder;
	private final DeliveryRequestPersistenceService persistenceService;
	private final DeliveryAssignmentService assignmentService;
	private final ConfirmedRabbitPublisher publisher;
	private final DeliveryProperties properties;
	private final DeliveryMetrics metrics;

	public DeliveryRequestedListener(
			DeliveryRequestedEventDecoder decoder,
			DeliveryRequestPersistenceService persistenceService,
			DeliveryAssignmentService assignmentService,
			ConfirmedRabbitPublisher publisher,
			DeliveryProperties properties,
			DeliveryMetrics metrics) {
		this.decoder = decoder;
		this.persistenceService = persistenceService;
		this.assignmentService = assignmentService;
		this.publisher = publisher;
		this.properties = properties;
		this.metrics = metrics;
	}

	@RabbitListener(queues = "${delivery.rabbitmq.topology.input-queue}")
	public void receive(Message message, Channel channel) throws IOException {
		long startedAt = System.nanoTime();
		long deliveryTag = message.getMessageProperties().getDeliveryTag();
		try {
			DeliveryRequestedEvent event;
			try {
				event = decoder.decode(message.getBody());
			} catch (InvalidDeliveryRequestedEventException exception) {
				metrics.recordEventIntake(EventOutcome.INVALID);
				deadLetter(message, exception.reasonCode(), channel, deliveryTag);
				return;
			}
			boolean inserted = persistenceService.persist(event);
			assignmentService.assignNextPendingDelivery(event.deliveryAddress().city());
			channel.basicAck(deliveryTag, false);
			metrics.recordEventIntake(inserted ? EventOutcome.ACCEPTED : EventOutcome.DUPLICATE);
		} catch (ConflictingDeliveryRequestException exception) {
			metrics.recordEventIntake(EventOutcome.CONFLICT);
			deadLetter(message, exception.reasonCode(), channel, deliveryTag);
		} catch (DataAccessException exception) {
			LOGGER.warn("MongoDB could not persist or assign a delivery request; requeueing the message.", exception);
			channel.basicNack(deliveryTag, false, true);
			metrics.recordEventIntake(EventOutcome.REQUEUED);
		} finally {
			metrics.recordEventProcessing(java.time.Duration.ofNanos(System.nanoTime() - startedAt));
		}
	}

	private void deadLetter(Message source, String reasonCode, Channel channel, long deliveryTag)
			throws IOException {
		MessageProperties messageProperties =
				MessagePropertiesBuilder.fromClonedProperties(source.getMessageProperties()).build();
		messageProperties.setHeader(FAILURE_REASON_HEADER, reasonCode);
		publisher.publishDeadLetterAndAcknowledge(
				new Message(source.getBody(), messageProperties),
				channel,
				deliveryTag);
	}
}
