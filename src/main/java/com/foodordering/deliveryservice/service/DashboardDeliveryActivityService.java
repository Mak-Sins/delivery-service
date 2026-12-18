package com.foodordering.deliveryservice.service;

import java.util.List;

import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse;
import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse.ActiveDeliverySummary;
import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse.CompletedDeliverySummary;
import com.foodordering.deliveryservice.persistence.DeliveryActivityRecord;
import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardDeliveryActivityService {

	private final DeliveryJdbcRepository repository;

	public DashboardDeliveryActivityService(DeliveryJdbcRepository repository) {
		this.repository = repository;
	}

	@Transactional(readOnly = true)
	public DashboardDeliveryActivityResponse getActivity() {
		List<ActiveDeliverySummary> activeDeliveries = repository.findActiveDeliveries()
				.stream()
				.map(DashboardDeliveryActivityService::toActiveSummary)
				.toList();
		List<CompletedDeliverySummary> recentCompletedDeliveries = repository.findRecentCompletedDeliveries()
				.stream()
				.map(DashboardDeliveryActivityService::toCompletedSummary)
				.toList();
		return new DashboardDeliveryActivityResponse(activeDeliveries, recentCompletedDeliveries);
	}

	private static ActiveDeliverySummary toActiveSummary(DeliveryActivityRecord delivery) {
		return new ActiveDeliverySummary(
				delivery.orderId(),
				delivery.city(),
				delivery.status(),
				delivery.requestedAt(),
				delivery.assignedAt(),
				delivery.assignedDriverId());
	}

	private static CompletedDeliverySummary toCompletedSummary(DeliveryActivityRecord delivery) {
		return new CompletedDeliverySummary(
				delivery.orderId(),
				delivery.city(),
				delivery.status(),
				delivery.requestedAt(),
				delivery.assignedAt(),
				delivery.assignedDriverId(),
				delivery.completedAt());
	}
}
