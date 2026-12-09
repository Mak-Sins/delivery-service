package com.foodordering.deliveryservice.service;

public enum DriverTransitionScheduleOutcome {
	SCHEDULED,
	IDEMPOTENT_REPLAY,
	CONFLICTING_SCHEDULE,
	STALE,
	UNKNOWN_DRIVER,
	REJECTED
}
