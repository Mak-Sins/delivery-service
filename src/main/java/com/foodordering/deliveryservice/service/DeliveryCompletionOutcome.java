package com.foodordering.deliveryservice.service;

public enum DeliveryCompletionOutcome {
	COMPLETED,
	ALREADY_COMPLETED,
	UNKNOWN_ASSIGNMENT,
	ASSIGNMENT_MISMATCH,
	CONFLICTING_REPLAY
}
