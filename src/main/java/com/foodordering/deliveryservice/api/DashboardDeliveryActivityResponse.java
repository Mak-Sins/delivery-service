package com.foodordering.deliveryservice.api;

import java.time.Instant;
import java.util.List;

import com.foodordering.deliveryservice.persistence.DeliveryStatus;

public record DashboardDeliveryActivityResponse(
		List<ActiveDeliverySummary> activeDeliveries,
		List<CompletedDeliverySummary> recentCompletedDeliveries) {

	public record ActiveDeliverySummary(
			String orderId,
			String city,
			DeliveryStatus status,
			Instant requestedAt,
			Instant assignedAt,
			String assignedDriverId) {
	}

	public record CompletedDeliverySummary(
			String orderId,
			String city,
			DeliveryStatus status,
			Instant requestedAt,
			Instant assignedAt,
			String assignedDriverId,
			Instant completedAt) {
	}
}
