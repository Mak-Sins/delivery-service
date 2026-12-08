package com.foodordering.deliveryservice.messaging;

import java.time.OffsetDateTime;
import java.util.Set;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record DeliveryRequestedEvent(
		@NotNull @Min(1) @Max(1) Integer eventVersion,
		@NotBlank @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") String eventId,
		@NotBlank @Pattern(regexp = "^DeliveryRequested$") String eventType,
		@NotBlank @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") String orderId,
		@NotNull OffsetDateTime requestedAt,
		@NotNull @Valid Address deliveryAddress) {

	public record Address(
			@NotBlank String city,
			@NotBlank String streetName,
			@NotNull @Min(1) @Max(50) Integer houseNumber) {

		private static final Set<String> CITIES = Set.of(
				"Beograd", "Novi Sad", "Niš", "Kragujevac", "Subotica");
		private static final Set<String> STREETS = Set.of(
				"Nigrutinova",
				"Moskrijeva",
				"Mikrijeva",
				"Teslina",
				"Ajnštajnova",
				"Duleta Pacova",
				"Maksimova",
				"Babina",
				"Dedina",
				"Ćalova",
				"Kevina",
				"Kevina Pantera",
				"Lebronova");

		@AssertTrue(message = "deliveryAddress.city must be supported")
		public boolean isSupportedCity() {
			return city != null && CITIES.contains(city);
		}

		@AssertTrue(message = "deliveryAddress.streetName must be supported")
		public boolean isSupportedStreet() {
			return streetName != null && STREETS.contains(streetName);
		}
	}
}
