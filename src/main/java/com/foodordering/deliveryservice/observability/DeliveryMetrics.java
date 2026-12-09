package com.foodordering.deliveryservice.observability;

import java.time.Duration;

import com.foodordering.deliveryservice.persistence.DeliveryDocument;
import com.foodordering.deliveryservice.persistence.DeliveryStatus;
import com.foodordering.deliveryservice.persistence.DriverDocument;
import com.foodordering.deliveryservice.persistence.DriverState;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchDocument;
import com.foodordering.deliveryservice.persistence.SimulatorDispatchStatus;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

@Component
public class DeliveryMetrics {

	private final MeterRegistry meterRegistry;

	public DeliveryMetrics(MeterRegistry meterRegistry, MongoTemplate mongoTemplate) {
		this.meterRegistry = meterRegistry;
		registerDeliveryGauges(mongoTemplate);
		registerDriverGauges(mongoTemplate);
		registerDispatchGauges(mongoTemplate);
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

	private void registerDeliveryGauges(MongoTemplate mongoTemplate) {
		for (DeliveryStatus status : DeliveryStatus.values()) {
			Gauge.builder(
							"delivery.delivery.state",
							mongoTemplate,
							template -> template.count(
									Query.query(Criteria.where("status").is(status)),
									DeliveryDocument.class))
					.tag("state", status.name())
					.register(meterRegistry);
		}
	}

	private void registerDriverGauges(MongoTemplate mongoTemplate) {
		for (DriverState state : DriverState.values()) {
			Gauge.builder(
							"delivery.driver.state",
							mongoTemplate,
							template -> template.count(
									Query.query(Criteria.where("state").is(state)),
									DriverDocument.class))
					.tag("state", state.name())
					.register(meterRegistry);
		}
	}

	private void registerDispatchGauges(MongoTemplate mongoTemplate) {
		for (SimulatorDispatchStatus status : SimulatorDispatchStatus.values()) {
			Gauge.builder(
							"delivery.assignment.work",
							mongoTemplate,
							template -> template.count(
									Query.query(Criteria.where("status").is(status)),
									SimulatorDispatchDocument.class))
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
}
