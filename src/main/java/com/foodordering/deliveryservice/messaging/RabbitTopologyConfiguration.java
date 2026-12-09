package com.foodordering.deliveryservice.messaging;

import java.util.List;

import com.foodordering.deliveryservice.config.DeliveryProperties;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class RabbitTopologyConfiguration {

	@Bean
	Declarables deliveryTopology(DeliveryProperties properties) {
		DeliveryProperties.Topology topology = properties.rabbitmq().topology();
		DirectExchange inputExchange = new DirectExchange(topology.inputExchange(), true, false);
		DirectExchange deadLetterExchange = new DirectExchange(topology.deadLetterExchange(), true, false);
		Queue inputQueue = QueueBuilder.durable(topology.inputQueue()).build();
		Queue deadLetterQueue = QueueBuilder.durable(topology.deadLetterQueue()).build();

		List<Declarable> declarations = List.of(
				inputExchange,
				deadLetterExchange,
				inputQueue,
				deadLetterQueue,
				BindingBuilder.bind(inputQueue).to(inputExchange).with(topology.inputRoutingKey()),
				BindingBuilder.bind(deadLetterQueue)
						.to(deadLetterExchange)
						.with(topology.deadLetterRoutingKey()));
		return new Declarables(declarations);
	}
}
