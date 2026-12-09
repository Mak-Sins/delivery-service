package com.foodordering.deliveryservice.service;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedEvent;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

@Service
public class DeliveryRequestPersistenceService {

	private final MongoTemplate mongoTemplate;
	private final TransactionTemplate transactionTemplate;

	public DeliveryRequestPersistenceService(
			MongoTemplate mongoTemplate,
			PlatformTransactionManager transactionManager) {
		this.mongoTemplate = mongoTemplate;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public boolean persist(DeliveryRequestedEvent event) {
		DeliveryDocument byEventId = findByEventId(event.eventId());
		if (byEventId != null) {
			ensureEquivalentEvent(byEventId, event);
			return false;
		}

		DeliveryDocument byOrderId = findByOrderId(event.orderId());
		if (byOrderId != null) {
			ensureEquivalentAddress(byOrderId, event);
			return false;
		}

		try {
			transactionTemplate.executeWithoutResult(status -> mongoTemplate.insert(newDelivery(event)));
			return true;
		} catch (DuplicateKeyException exception) {
			resolveDuplicateKey(event, exception);
			return false;
		}
	}

	private void resolveDuplicateKey(DeliveryRequestedEvent event, DuplicateKeyException exception) {
		DeliveryDocument byEventId = findByEventId(event.eventId());
		if (byEventId != null) {
			ensureEquivalentEvent(byEventId, event);
			return;
		}

		DeliveryDocument byOrderId = findByOrderId(event.orderId());
		if (byOrderId != null) {
			ensureEquivalentAddress(byOrderId, event);
			return;
		}

		throw exception;
	}

	private DeliveryDocument findByEventId(String eventId) {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("eventId").is(eventId)),
				DeliveryDocument.class);
	}

	private DeliveryDocument findByOrderId(String orderId) {
		return mongoTemplate.findOne(
				Query.query(Criteria.where("orderId").is(orderId)),
				DeliveryDocument.class);
	}

	private static void ensureEquivalentEvent(DeliveryDocument existing, DeliveryRequestedEvent event) {
		if (!existing.orderId().equals(event.orderId())
				|| !existing.address().equals(toAddress(event.deliveryAddress()))
				|| !existing.requestedAt().equals(event.requestedAt().toInstant())) {
			throw new ConflictingDeliveryRequestException(
					ConflictingDeliveryRequestException.CONFLICTING_EVENT_ID);
		}
	}

	private static void ensureEquivalentAddress(DeliveryDocument existing, DeliveryRequestedEvent event) {
		if (!existing.address().equals(toAddress(event.deliveryAddress()))) {
			throw new ConflictingDeliveryRequestException(
					ConflictingDeliveryRequestException.CONFLICTING_ORDER_ID);
		}
	}

	private static DeliveryDocument newDelivery(DeliveryRequestedEvent event) {
		return new DeliveryDocument(
				null,
				event.orderId(),
				event.eventId(),
				null,
				toAddress(event.deliveryAddress()),
				DeliveryStatus.PENDING,
				event.requestedAt().toInstant(),
				null,
				null,
				null,
				null,
				null);
	}

	private static DeliveryAddress toAddress(DeliveryRequestedEvent.Address address) {
		return new DeliveryAddress(address.city(), address.streetName(), address.houseNumber());
	}
}
