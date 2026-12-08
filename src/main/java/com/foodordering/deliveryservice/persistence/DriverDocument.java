package com.foodordering.deliveryservice.persistence;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("drivers")
public record DriverDocument(
		@Id String id,
		String city,
		DriverState state,
		long stateVersion,
		Instant stateChangedAt,
		Instant nextTransitionAt,
		String activeAssignmentId) {
}
