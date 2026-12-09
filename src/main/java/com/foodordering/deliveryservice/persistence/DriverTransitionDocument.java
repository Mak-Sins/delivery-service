package com.foodordering.deliveryservice.persistence;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("driver_transitions")
public record DriverTransitionDocument(
		@Id String transitionId,
		String driverId,
		DriverState expectedState,
		long expectedStateVersion,
		DriverState targetState,
		Instant occurredAt,
		Instant nextTransitionAt) {
}
