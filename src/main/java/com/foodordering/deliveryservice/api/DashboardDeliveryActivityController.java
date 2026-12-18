package com.foodordering.deliveryservice.api;

import com.foodordering.deliveryservice.service.DashboardDeliveryActivityService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/dashboard")
public class DashboardDeliveryActivityController {

	private final DashboardDeliveryActivityService activityService;

	public DashboardDeliveryActivityController(DashboardDeliveryActivityService activityService) {
		this.activityService = activityService;
	}

	@GetMapping("/deliveries")
	public DashboardDeliveryActivityResponse getActivity() {
		return activityService.getActivity();
	}
}
