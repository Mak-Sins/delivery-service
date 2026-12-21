# Spec Delta

## Purpose

Defines Prometheus-visible completion, physical delivery-duration, and assignment-wait measurements for Delivery lifecycle events.

## ADDED Requirements

### Requirement: Completed deliveries are counted once
Delivery MUST expose a `deliveries_completed_total` counter that increments only when a delivery first transitions to completed.

#### Scenario: A delivery completes for the first time
- **WHEN** a valid completion updates a delivery from assigned to completed
- **THEN** the completed-delivery counter increments once

#### Scenario: A completion replay is accepted
- **WHEN** the same completion is replayed with the same completion event and timestamp
- **THEN** the completed-delivery counter does not increment

### Requirement: Physical delivery duration is observable
Delivery MUST expose `delivery_duration_seconds` as a histogram measured from assignment to completion.

#### Scenario: A delivery completes
- **WHEN** an assigned delivery reaches its first completion
- **THEN** the service records one duration observation using the persisted assignment and completion timestamps

#### Scenario: Prometheus scrapes delivery duration
- **WHEN** Prometheus scrapes the Delivery endpoint after observations are recorded
- **THEN** bucket, count, and sum series are available for `delivery_duration_seconds`

### Requirement: Assignment waiting time is observable
Delivery MUST expose `delivery_waiting_time_seconds` as a histogram measured from request submission to assignment.

#### Scenario: A pending delivery is assigned
- **WHEN** a pending delivery receives an assignment
- **THEN** the service records one waiting-time observation using the persisted request and assignment timestamps

#### Scenario: Prometheus scrapes assignment waiting time
- **WHEN** Prometheus scrapes the Delivery endpoint after observations are recorded
- **THEN** bucket, count, and sum series are available for `delivery_waiting_time_seconds`

### Requirement: Existing metrics remain the sources for derived views
Delivery MUST preserve `delivery_event_intake_total`, `delivery_delivery_state`, and `delivery_assignment_duration_seconds` as the sources for delivery-request, pending-delivery, and failed-assignment views.

#### Scenario: A platform dashboard derives delivery views
- **WHEN** the dashboard needs request, pending, or failed-assignment measurements
- **THEN** it uses the existing series without registering duplicate raw metrics

### Requirement: Lifecycle metric labels remain bounded
Lifecycle metrics MUST NOT contain order, delivery, assignment, driver, city, or other per-request identifiers.

#### Scenario: Distinct deliveries produce lifecycle measurements
- **WHEN** multiple deliveries have distinct identifiers but the same lifecycle outcome
- **THEN** their observations contribute to the same metric series
