package com.foodordering.deliveryservice.service;

import java.time.Instant;

public record SimulatorAssignmentRequest(
		String assignmentId,
		String orderId,
		String driverId,
		Instant completionDueAt) {
}
