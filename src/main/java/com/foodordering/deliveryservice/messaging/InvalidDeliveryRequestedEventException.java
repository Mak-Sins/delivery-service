package com.foodordering.deliveryservice.messaging;

public class InvalidDeliveryRequestedEventException extends RuntimeException {

	private final String reasonCode;

	public InvalidDeliveryRequestedEventException(String reasonCode, Throwable cause) {
		super(reasonCode, cause);
		this.reasonCode = reasonCode;
	}

	public String reasonCode() {
		return reasonCode;
	}
}
