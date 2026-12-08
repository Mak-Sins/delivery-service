package com.foodordering.deliveryservice.api;

import java.time.Instant;
import java.util.List;

import com.foodordering.deliveryservice.persistence.DriverState;

public record CourierSnapshotResponse(
		List<DriverSnapshot> drivers,
		List<ActiveAssignmentSnapshot> activeAssignments) {

	public record DriverSnapshot(
			String driverId,
			String city,
			DriverState state,
			long stateVersion,
			Instant stateChangedAt,
			Instant nextTransitionAt,
			String activeAssignmentId) {
	}

	public record ActiveAssignmentSnapshot(
			String assignmentId,
			String orderId,
			String driverId,
			Instant completionDueAt) {
	}
}
