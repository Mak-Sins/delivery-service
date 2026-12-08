package com.foodordering.deliveryservice.api;

import java.time.Instant;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record SimulationDeadlineRequest(
		@PositiveOrZero long expectedStateVersion,
		@NotNull Instant deadline) {
}
