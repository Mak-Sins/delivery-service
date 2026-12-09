package com.foodordering.deliveryservice.service;

public enum DriverTransitionOutcome {
	APPLIED,
	IDEMPOTENT_REPLAY,
	STALE,
	REJECTED,
	UNKNOWN_DRIVER,
	CONFLICTING_REPLAY
}
