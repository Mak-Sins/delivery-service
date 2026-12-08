package com.foodordering.deliveryservice.service;

public class ConflictingDeliveryRequestException extends RuntimeException {

	public static final String CONFLICTING_ORDER_ID = "CONFLICTING_ORDER_ID";
	public static final String CONFLICTING_EVENT_ID = "CONFLICTING_EVENT_ID";

	private final String reasonCode;

	public ConflictingDeliveryRequestException(String reasonCode) {
		super(reasonCode);
		this.reasonCode = reasonCode;
	}

	public String reasonCode() {
		return reasonCode;
	}
}
