package com.foodordering.deliveryservice.messaging;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.foodordering.deliveryservice.config.DeliveryProperties;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.MessagePropertiesBuilder;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
public class ConfirmedRabbitPublisher {

	private final RabbitTemplate rabbitTemplate;
	private final DeliveryProperties properties;

	public ConfirmedRabbitPublisher(RabbitTemplate rabbitTemplate, DeliveryProperties properties) {
		this.rabbitTemplate = rabbitTemplate;
		this.properties = properties;
	}

	public void publishDeadLetterAndAcknowledge(
			Message source, Channel sourceChannel, long deliveryTag) throws IOException {
		DeliveryProperties.Topology topology = properties.rabbitmq().topology();
		CorrelationData correlationData = new CorrelationData(UUID.randomUUID().toString());
		rabbitTemplate.send(
				topology.deadLetterExchange(),
				topology.deadLetterRoutingKey(),
				persistentCopy(source),
				correlationData);

		CorrelationData.Confirm confirm;
		try {
			confirm = correlationData.getFuture().get(
					properties.rabbitmq().publisherConfirmTimeoutMillis(),
					TimeUnit.MILLISECONDS);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for the dead-letter publisher confirm.", exception);
		} catch (TimeoutException exception) {
			throw new IllegalStateException("Timed out waiting for the dead-letter publisher confirm.", exception);
		} catch (ExecutionException exception) {
			throw new IllegalStateException("Dead-letter publication confirmation failed.", exception);
		}

		if (!confirm.ack()) {
			throw new IllegalStateException("RabbitMQ negatively acknowledged the dead-letter publication.");
		}
		if (correlationData.getReturned() != null) {
			throw new IllegalStateException("RabbitMQ returned the dead-letter publication as unroutable.");
		}

		sourceChannel.basicAck(deliveryTag, false);
	}

	private static Message persistentCopy(Message source) {
		MessageProperties messageProperties =
				MessagePropertiesBuilder.fromClonedProperties(source.getMessageProperties()).build();
		messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
		return new Message(source.getBody(), messageProperties);
	}
}
