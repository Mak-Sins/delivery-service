package com.foodordering.deliveryservice.service;

import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.foodordering.deliveryservice.messaging.DeliveryRequestedEvent;
import com.foodordering.deliveryservice.persistence.DeliveryAddress;
import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DeliveryRequestPersistenceService {

	private final DeliveryJdbcRepository repository;
	private final TransactionTemplate transactionTemplate;

	public DeliveryRequestPersistenceService(
			DeliveryJdbcRepository repository,
			PlatformTransactionManager transactionManager) {
		this.repository = repository;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	public boolean persist(DeliveryRequestedEvent event) {
		DeliveryDocument byEventId = repository.findDeliveryByEventId(event.eventId());
		if (byEventId != null) {
			ensureEquivalentEvent(byEventId, event);
			return false;
		}

		DeliveryDocument byOrderId = repository.findDeliveryByOrderId(event.orderId());
		if (byOrderId != null) {
			ensureEquivalentAddress(byOrderId, event);
			return false;
		}

		try {
			transactionTemplate.executeWithoutResult(status -> repository.insertDelivery(newDelivery(event)));
			return true;
		} catch (DuplicateKeyException exception) {
			resolveDuplicateKey(event, exception);
			return false;
		}
	}

	private void resolveDuplicateKey(DeliveryRequestedEvent event, DuplicateKeyException exception) {
		DeliveryDocument byEventId = repository.findDeliveryByEventId(event.eventId());
		if (byEventId != null) {
			ensureEquivalentEvent(byEventId, event);
			return;
		}

		DeliveryDocument byOrderId = repository.findDeliveryByOrderId(event.orderId());
		if (byOrderId != null) {
			ensureEquivalentAddress(byOrderId, event);
			return;
		}

		throw exception;
	}

	private static void ensureEquivalentEvent(DeliveryDocument existing, DeliveryRequestedEvent event) {
		if (!existing.orderId().equals(event.orderId())
				|| !existing.address().equals(toAddress(event.deliveryAddress()))
				|| !existing.requestedAt().equals(
						event.requestedAt().toInstant().truncatedTo(ChronoUnit.MICROS))) {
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
				UUID.randomUUID().toString(),
				event.orderId(),
				event.eventId(),
				null,
				toAddress(event.deliveryAddress()),
				DeliveryStatus.PENDING,
				event.requestedAt().toInstant().truncatedTo(ChronoUnit.MICROS),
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
