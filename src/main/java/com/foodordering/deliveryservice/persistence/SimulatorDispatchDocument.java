package com.foodordering.deliveryservice.persistence;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("simulator_dispatch")
public record SimulatorDispatchDocument(
		@Id String id,
		String orderId,
		String driverId,
		Instant completionDueAt,
		SimulatorDispatchStatus status,
		int attemptCount,
		Instant nextAttemptAt,
		Instant leaseUntil,
		String leaseToken,
		Instant createdAt,
		Instant updatedAt,
		Instant dispatchedAt,
		String lastError) {
}
