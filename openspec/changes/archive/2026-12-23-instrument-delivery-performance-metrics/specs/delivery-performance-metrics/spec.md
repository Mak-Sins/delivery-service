# Spec Delta

## Purpose

Defines Prometheus-visible latency and connection-pool measurements for the Delivery assignment path so operators can establish and compare performance baselines.

## ADDED Requirements

### Requirement: Driver selection and assignment latency are observable
Delivery MUST expose histogram metrics `driver_selection_duration_seconds` and `delivery_assignment_duration_seconds`, measured in seconds and suitable for Prometheus percentile queries.

#### Scenario: Driver selection returns a candidate or no candidate
- **WHEN** an assignment attempt performs driver selection
- **THEN** the service records one histogram observation tagged with a bounded outcome describing whether a candidate was selected

#### Scenario: Assignment reaches a terminal result
- **WHEN** an assignment attempt succeeds, finds no work or available driver, or fails
- **THEN** the service records one `delivery_assignment_duration_seconds` observation for the full attempt, including any transaction retries, with a bounded outcome label

#### Scenario: Prometheus scrapes assignment latency
- **WHEN** Prometheus scrapes the Delivery metrics endpoint after observations have been recorded
- **THEN** histogram bucket, count, and sum series are available for both duration metrics so quantiles can be derived

### Requirement: Assignment database operations expose query latency
Delivery MUST expose `db_query_duration_seconds` as a histogram for selected database operations on the assignment path, using a finite operation label and seconds as the unit.

#### Scenario: An instrumented assignment query completes
- **WHEN** an instrumented assignment-path database operation succeeds or fails
- **THEN** the service records its duration with the operation and bounded outcome labels

### Requirement: Performance metric labels remain bounded
Delivery performance metrics MUST use only bounded operation and outcome labels and MUST NOT include order, driver, assignment, city, SQL text, or other per-request values.

#### Scenario: Requests contain distinct identifiers
- **WHEN** different orders, drivers, or assignments produce measurements with the same operation and outcome
- **THEN** those measurements contribute to the same metric series

### Requirement: Hikari pending connections use the standard pool metric
When the Delivery Hikari datasource is bound to Micrometer, the Prometheus endpoint MUST expose `hikaricp_connections_pending` without registering a duplicate custom gauge.

#### Scenario: Connections are waiting for the pool
- **WHEN** datasource-pool instrumentation reports pending connection requests
- **THEN** the standard Hikari pending-connections metric is scrapeable from Delivery
