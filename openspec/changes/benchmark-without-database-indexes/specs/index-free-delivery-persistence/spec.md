# Spec Delta

## Purpose

Provides an opt-in zero-index persistence mode for measuring Delivery Service database performance while preserving delivery identity, deduplication, and lifecycle behavior.

## ADDED Requirements

### Requirement: Benchmark persistence schema has no application-table indexes
The benchmark persistence mode MUST use application data tables without indexes, including indexes created by primary-key or unique constraints.

#### Scenario: Initialize the benchmark schema
- **WHEN** the service initializes its benchmark database schema
- **THEN** its delivery, driver, dispatch, transition, and completion application tables have no indexes

### Requirement: Delivery request replays remain idempotent
The benchmark persistence mode MUST preserve the existing deduplication and conflict behavior for repeated delivery-request events and order IDs.

#### Scenario: Replay an equivalent delivery request
- **WHEN** an equivalent event or order ID is received again
- **THEN** no additional delivery is stored and the request is treated as an equivalent replay

#### Scenario: Reuse a delivery identity with conflicting data
- **WHEN** an existing event ID or order ID is reused with non-equivalent data
- **THEN** the service reports the existing delivery-request conflict outcome and stores no additional delivery

### Requirement: Driver transitions remain idempotent without indexes
The benchmark persistence mode MUST preserve transition identity and state-version checks when transitions are repeated or submitted concurrently.

#### Scenario: Replay an equivalent driver transition
- **WHEN** an equivalent transition with an existing transition ID is submitted
- **THEN** it is treated as an idempotent replay and is not applied a second time

#### Scenario: Submit a conflicting transition with an existing ID
- **WHEN** an existing transition ID is reused for a different transition
- **THEN** the service reports a conflicting replay and does not apply the transition

### Requirement: Delivery lifecycle invariants remain enforced
The benchmark persistence mode MUST preserve delivery, driver-assignment, simulator-dispatch, and daily-completion invariants that are enforced by database indexes, constraints, or upsert operations in the normal mode.

#### Scenario: Process delivery and driver state changes
- **WHEN** a delivery is requested, assigned, completed, or retried in the benchmark mode
- **THEN** the service does not create duplicate identities or invalid lifecycle relationships

#### Scenario: Record a driver daily completion
- **WHEN** completion counts are updated repeatedly for the same driver and date
- **THEN** one logical driver-and-date count is maintained and incremented according to the completed deliveries

### Requirement: Normal delivery persistence remains the default
The no-index persistence mode MUST require explicit opt-in and MUST NOT change the normal indexed schema or persistence behavior.

#### Scenario: Start without benchmark opt-in
- **WHEN** the service starts without the no-index benchmark configuration
- **THEN** it uses the normal indexed schema and persistence behavior
