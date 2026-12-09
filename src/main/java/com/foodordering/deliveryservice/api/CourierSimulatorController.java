package com.foodordering.deliveryservice.api;

import com.foodordering.deliveryservice.service.CourierSnapshotService;
import com.foodordering.deliveryservice.service.DeliveryCompletionOutcome;
import com.foodordering.deliveryservice.service.DeliveryCompletionService;
import com.foodordering.deliveryservice.service.DriverTransitionOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleOutcome;
import com.foodordering.deliveryservice.service.DriverTransitionScheduleService;
import com.foodordering.deliveryservice.service.DriverTransitionService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1")
public class CourierSimulatorController {

	private final CourierSnapshotService snapshotService;
	private final DriverTransitionService transitionService;
	private final DriverTransitionScheduleService scheduleService;
	private final DeliveryCompletionService completionService;

	public CourierSimulatorController(
			CourierSnapshotService snapshotService,
			DriverTransitionService transitionService,
			DriverTransitionScheduleService scheduleService,
			DeliveryCompletionService completionService) {
		this.snapshotService = snapshotService;
		this.transitionService = transitionService;
		this.scheduleService = scheduleService;
		this.completionService = completionService;
	}

	@GetMapping("/courier/snapshot")
	public CourierSnapshotResponse getSnapshot() {
		return snapshotService.getSnapshot();
	}

	@PostMapping("/drivers/{driverId}/transitions")
	public ResponseEntity<SimulatorCommandResponse> applyTransition(
			@PathVariable String driverId,
			@Valid @RequestBody DriverTransitionRequest request) {
		DriverTransitionOutcome outcome = transitionService.applyTransition(
				driverId,
				request.transitionId(),
				request.expectedState(),
				request.expectedStateVersion(),
				request.targetState(),
				request.occurredAt(),
				request.nextTransitionAt());
		return transitionResponse(outcome);
	}

	@PutMapping("/drivers/{driverId}/simulation-deadline")
	public ResponseEntity<SimulatorCommandResponse> scheduleDeadline(
			@PathVariable String driverId,
			@Valid @RequestBody SimulationDeadlineRequest request) {
		DriverTransitionScheduleOutcome outcome = scheduleService.scheduleNextTransition(
				driverId,
				request.expectedStateVersion(),
				request.deadline());
		return scheduleResponse(outcome);
	}

	@PostMapping("/assignments/{assignmentId}/complete")
	public ResponseEntity<SimulatorCommandResponse> completeAssignment(
			@PathVariable String assignmentId,
			@Valid @RequestBody AssignmentCompletionRequest request) {
		DeliveryCompletionOutcome outcome = completionService.complete(
				assignmentId,
				request.completionEventId(),
				request.completedAt());
		return completionResponse(outcome);
	}

	private static ResponseEntity<SimulatorCommandResponse> transitionResponse(DriverTransitionOutcome outcome) {
		return switch (outcome) {
			case APPLIED, IDEMPOTENT_REPLAY -> response(HttpStatus.OK, outcome.name());
			case UNKNOWN_DRIVER -> response(HttpStatus.NOT_FOUND, outcome.name());
			case STALE, CONFLICTING_REPLAY -> response(HttpStatus.CONFLICT, outcome.name());
			case REJECTED -> response(HttpStatus.UNPROCESSABLE_ENTITY, outcome.name());
		};
	}

	private static ResponseEntity<SimulatorCommandResponse> scheduleResponse(
			DriverTransitionScheduleOutcome outcome) {
		return switch (outcome) {
			case SCHEDULED, IDEMPOTENT_REPLAY -> response(HttpStatus.OK, outcome.name());
			case UNKNOWN_DRIVER -> response(HttpStatus.NOT_FOUND, outcome.name());
			case STALE, CONFLICTING_SCHEDULE -> response(HttpStatus.CONFLICT, outcome.name());
			case REJECTED -> response(HttpStatus.UNPROCESSABLE_ENTITY, outcome.name());
		};
	}

	private static ResponseEntity<SimulatorCommandResponse> completionResponse(DeliveryCompletionOutcome outcome) {
		return switch (outcome) {
			case COMPLETED, ALREADY_COMPLETED -> response(HttpStatus.OK, outcome.name());
			case UNKNOWN_ASSIGNMENT -> response(HttpStatus.NOT_FOUND, outcome.name());
			case ASSIGNMENT_MISMATCH, CONFLICTING_REPLAY -> response(HttpStatus.CONFLICT, outcome.name());
		};
	}

	private static ResponseEntity<SimulatorCommandResponse> response(HttpStatus status, String outcome) {
		return ResponseEntity.status(status).body(new SimulatorCommandResponse(outcome));
	}
}
