package com.foodordering.deliveryservice.observability;

import java.time.Duration;

import com.foodordering.deliveryservice.persistence.DeliveryJdbcRepository;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DeliveryMetrics {

	private static final Logger LOGGER = LoggerFactory.getLogger(DeliveryMetrics.class);

	private final MeterRegistry meterRegistry;

	public DeliveryMetrics(MeterRegistry meterRegistry, DeliveryJdbcRepository repository) {
		this.meterRegistry = meterRegistry;
		registerDeliveryGauges(repository);
		registerDriverGauges(repository);
		registerDispatchGauges(repository);
	}

	public void recordEventIntake(EventOutcome outcome) {
		Counter.builder("delivery.event.intake")
				.tag("outcome", outcome.value)
				.register(meterRegistry)
				.increment();
	}

	public void recordEventProcessing(Duration duration) {
		Timer.builder("delivery.event.processing")
				.register(meterRegistry)
				.record(duration);
	}

	public void recordSimulatorDispatch(DispatchOutcome outcome) {
		Counter.builder("delivery.simulator.dispatch")
				.tag("outcome", outcome.value)
				.register(meterRegistry)
				.increment();
	}

	public void recordSimulatorHttpDuration(Duration duration) {
		Timer.builder("delivery.simulator.http")
				.register(meterRegistry)
				.record(duration);
	}

	public void recordCompletedDelivery() {
		Counter.builder("deliveries.completed")
				.register(meterRegistry)
				.increment();
	}

	public void recordDeliveryDuration(Duration duration) {
		recordLifecycleDuration("delivery.duration", duration);
	}

	public void recordWaitingTime(Duration duration) {
		recordLifecycleDuration("delivery.waiting.time", duration);
	}

	public void recordDriverSelectionDuration(Duration duration, DriverSelectionOutcome outcome) {
		Timer.builder("driver.selection.duration")
				.tag("outcome", outcome.value)
				.register(meterRegistry)
				.record(duration);
	}

	public void recordAssignmentDuration(Duration duration, AssignmentOutcome outcome) {
		Timer.builder("delivery.assignment.duration")
				.tag("outcome", outcome.value)
				.register(meterRegistry)
				.record(duration);
	}

	public void recordDbQueryDuration(
			Duration duration,
			DbOperation operation,
			DbQueryOutcome outcome) {
		Timer.builder("db.query.duration")
				.tag("operation", operation.value)
				.tag("outcome", outcome.value)
				.register(meterRegistry)
				.record(duration);
	}

	private void recordLifecycleDuration(String name, Duration duration) {
		if (duration.isNegative()) {
			LOGGER.warn("Skipping negative lifecycle duration for metric {}", name);
			return;
		}
		Timer.builder(name)
				.register(meterRegistry)
				.record(duration);
	}

	private void registerDeliveryGauges(DeliveryJdbcRepository repository) {
		for (DeliveryStatus status : DeliveryStatus.values()) {
			Gauge.builder(
							"delivery.delivery.state",
							repository,
							store -> store.countDeliveries(status))
					.tag("state", status.name())
					.register(meterRegistry);
		}
	}

	private void registerDriverGauges(DeliveryJdbcRepository repository) {
		for (DriverState state : DriverState.values()) {
			Gauge.builder(
							"delivery.driver.state",
							repository,
							store -> store.countDrivers(state))
					.tag("state", state.name())
					.register(meterRegistry);
		}
	}

	private void registerDispatchGauges(DeliveryJdbcRepository repository) {
		for (SimulatorDispatchStatus status : SimulatorDispatchStatus.values()) {
			Gauge.builder(
							"delivery.assignment.work",
							repository,
							store -> store.countDispatches(status))
					.tag("state", status.name())
					.register(meterRegistry);
		}
	}

	public enum EventOutcome {
		ACCEPTED("accepted"),
		DUPLICATE("duplicate"),
		INVALID("invalid"),
		CONFLICT("conflict"),
		REQUEUED("requeued");

		private final String value;

		EventOutcome(String value) {
			this.value = value;
		}
	}

	public enum DispatchOutcome {
		ACCEPTED("accepted"),
		REJECTED("rejected"),
		TIMEOUT("timeout"),
		IO_ERROR("io_error"),
		INTERRUPTED("interrupted"),
		SERIALIZATION_ERROR("serialization_error");

		private final String value;

		DispatchOutcome(String value) {
			this.value = value;
		}
	}

	public enum DriverSelectionOutcome {
		SELECTED("selected"),
		NO_AVAILABLE_DRIVER("no_available_driver"),
		ERROR("error");

		private final String value;

		DriverSelectionOutcome(String value) {
			this.value = value;
		}
	}

	public enum AssignmentOutcome {
		ASSIGNED("assigned"),
		NO_PENDING_DELIVERY("no_pending_delivery"),
		NO_AVAILABLE_DRIVER("no_available_driver"),
		ERROR("error");

		private final String value;

		AssignmentOutcome(String value) {
			this.value = value;
		}
	}

	public enum DbOperation {
		FIND_PENDING_DELIVERY("find_pending_delivery"),
		FIND_AVAILABLE_DRIVER("find_available_driver"),
		ASSIGN_DRIVER("assign_driver"),
		ASSIGN_DELIVERY("assign_delivery"),
		INSERT_DISPATCH("insert_dispatch");

		private final String value;

		DbOperation(String value) {
			this.value = value;
		}
	}

	public enum DbQueryOutcome {
		SUCCESS("success"),
		ERROR("error");

		private final String value;

		DbQueryOutcome(String value) {
			this.value = value;
		}
	}
}
