package com.foodordering.deliveryservice.messaging;

import java.util.Comparator;
import java.util.Set;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.springframework.stereotype.Component;

@Component
public class DeliveryRequestedEventDecoder {

	private final ObjectReader eventReader;
	private final Validator validator;

	public DeliveryRequestedEventDecoder(ObjectMapper objectMapper, Validator validator) {
		this.eventReader = objectMapper.readerFor(DeliveryRequestedEvent.class)
				.with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
		this.validator = validator;
	}

	public DeliveryRequestedEvent decode(byte[] body) {
		DeliveryRequestedEvent event;
		try {
			event = eventReader.readValue(body);
		} catch (JacksonException exception) {
			throw new InvalidDeliveryRequestedEventException("INVALID_EVENT_JSON", exception);
		}
		if (event == null) {
			throw new InvalidDeliveryRequestedEventException("INVALID_EVENT_JSON", null);
		}

		Set<ConstraintViolation<DeliveryRequestedEvent>> violations = validator.validate(event);
		if (!violations.isEmpty()) {
			String property = violations.stream()
					.map(violation -> violation.getPropertyPath().toString())
					.sorted(Comparator.naturalOrder())
					.findFirst()
					.orElse("");
			throw new InvalidDeliveryRequestedEventException(reasonFor(property), null);
		}
		return event;
	}

	private static String reasonFor(String property) {
		if (property.startsWith("eventVersion")) {
			return "UNSUPPORTED_EVENT_VERSION";
		}
		if (property.startsWith("eventType")) {
			return "UNSUPPORTED_EVENT_TYPE";
		}
		if (property.startsWith("eventId")) {
			return "INVALID_EVENT_ID";
		}
		if (property.startsWith("orderId")) {
			return "INVALID_ORDER_ID";
		}
		if (property.startsWith("requestedAt")) {
			return "INVALID_REQUESTED_AT";
		}
		if (property.startsWith("deliveryAddress")) {
			return "INVALID_DELIVERY_ADDRESS";
		}
		return "INVALID_DELIVERY_EVENT";
	}
}
