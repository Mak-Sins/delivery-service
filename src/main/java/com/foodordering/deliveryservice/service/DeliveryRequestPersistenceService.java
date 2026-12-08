package com.foodordering.deliveryservice.service;

import java.time.Instant;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedEvent;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeliveryRequestPersistenceService {

	private final MongoTemplate mongoTemplate;

	public DeliveryRequestPersistenceService(MongoTemplate mongoTemplate) {
		this.mongoTemplate = mongoTemplate;
	}

	@Transactional
	public void persist(DeliveryRequestedEvent event) {
		DeliveryRequestedEvent.Address address = event.deliveryAddress();
		DeliveryDocument delivery = new DeliveryDocument(
				null,
				event.orderId(),
				event.eventId(),
				null,
				new DeliveryAddress(address.city(), address.streetName(), address.houseNumber()),
				DeliveryStatus.PENDING,
				event.requestedAt().toInstant(),
				null,
				null,
				null);
		mongoTemplate.insert(delivery);
	}
}
