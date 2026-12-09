package com.foodordering.deliveryservice.persistence;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("deliveries")
public record DeliveryDocument(
		@Id String id,
		@Indexed(name = "delivery_order_id_unique", unique = true) String orderId,
		@Indexed(name = "delivery_event_id_unique", unique = true) String eventId,
		@Indexed(name = "delivery_assignment_id_unique", unique = true, sparse = true) String assignmentId,
		DeliveryAddress address,
		DeliveryStatus status,
		Instant requestedAt,
		Instant assignedAt,
		String assignedDriverId,
		Instant completionDueAt,
		String completionEventId,
		Instant completedAt) {
}
