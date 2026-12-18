package com.foodordering.deliveryservice.persistence;

import java.time.Instant;

public record DeliveryActivityRecord(
		String orderId,
		String city,
		DeliveryStatus status,
		Instant requestedAt,
		Instant assignedAt,
		String assignedDriverId,
		Instant completedAt) {
}
