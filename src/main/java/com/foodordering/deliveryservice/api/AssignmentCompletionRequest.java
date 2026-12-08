package com.foodordering.deliveryservice.api;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AssignmentCompletionRequest(
		@NotBlank String completionEventId,
		@NotNull Instant completedAt) {
}
