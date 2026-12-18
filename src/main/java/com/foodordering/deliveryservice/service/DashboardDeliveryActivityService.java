package com.foodordering.deliveryservice.service;

import java.util.List;

import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse;
import com.foodordering.deliveryservice.api.DashboardDeliveryActivityResponse.DeliverySummary;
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
		List<DeliverySummary> activeDeliveries = repository.findActiveDeliveries()
				.stream()
				.map(DashboardDeliveryActivityService::toSummary)
				.toList();
		List<DeliverySummary> recentCompletedDeliveries = repository.findRecentCompletedDeliveries()
				.stream()
				.map(DashboardDeliveryActivityService::toSummary)
				.toList();
		return new DashboardDeliveryActivityResponse(activeDeliveries, recentCompletedDeliveries);
	}

	private static DeliverySummary toSummary(DeliveryActivityRecord delivery) {
		return new DeliverySummary(
				delivery.orderId(),
				delivery.city(),
				delivery.status(),
				delivery.requestedAt(),
				delivery.assignedAt(),
				delivery.assignedDriverId(),
				delivery.completedAt());
	}
}
