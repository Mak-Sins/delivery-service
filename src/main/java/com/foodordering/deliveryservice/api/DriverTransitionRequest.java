package com.foodordering.deliveryservice.api;

import java.time.Instant;

import com.foodordering.deliveryservice.persistence.DriverState;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record DriverTransitionRequest(
		@NotBlank String transitionId,
		@NotNull DriverState expectedState,
		@PositiveOrZero long expectedStateVersion,
		@NotNull DriverState targetState,
		@NotNull Instant occurredAt,
		Instant nextTransitionAt) {
}
