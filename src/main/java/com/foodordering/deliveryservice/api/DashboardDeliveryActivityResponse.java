package com.foodordering.deliveryservice.api;

import java.time.Instant;
import java.util.List;

import com.foodordering.deliveryservice.persistence.DeliveryStatus;

public record DashboardDeliveryActivityResponse(
		List<DeliverySummary> activeDeliveries,
		List<DeliverySummary> recentCompletedDeliveries) {

	public record DeliverySummary(
			String orderId,
			String city,
			DeliveryStatus status,
			Instant requestedAt,
			Instant assignedAt,
			String assignedDriverId,
			Instant completedAt) {
	}
}
