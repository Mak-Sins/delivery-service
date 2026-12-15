# Spec Delta

## Purpose

Defines PostgreSQL as the durable source of truth for Delivery-owned workflow records and specifies a verified migration from the existing MongoDB data.

## ADDED Requirements

### Requirement: Delivery workflow state is stored in PostgreSQL
Delivery Service MUST use PostgreSQL as the authoritative durable store for deliveries, drivers, simulator-dispatch work, and driver-transition records.

#### Scenario: Service starts against PostgreSQL
- **WHEN** Delivery Service starts with PostgreSQL available
- **THEN** it loads and persists its authoritative workflow state in PostgreSQL without requiring MongoDB

#### Scenario: PostgreSQL is unavailable
- **WHEN** Delivery Service cannot connect to PostgreSQL
- **THEN** readiness reports the persistence dependency as unavailable and the service does not acknowledge state-changing work as successfully persisted

### Requirement: Relational constraints preserve Delivery identity and assignment invariants
Delivery Service MUST enforce uniqueness and relationship constraints for its local delivery, driver, assignment, dispatch-work, and transition records.

#### Scenario: Duplicate delivery event is received
- **WHEN** Delivery Service receives an event or order identity already recorded
- **THEN** it creates no duplicate delivery or dispatch work

#### Scenario: Assignment updates multiple workflow records
- **WHEN** a delivery is assigned and simulator-dispatch work is created
- **THEN** the delivery and driver state changes and the dispatch-work record commit atomically or none of them become visible

#### Scenario: Order data belongs to another service
- **WHEN** a Delivery record stores an order ID
- **THEN** it treats that ID as an external service reference and does not require a foreign key to another service's database

### Requirement: MongoDB workflow data is migrated without loss
The migration MUST preserve the identities, state, timestamps, deadlines, retry/lease data, and transition records held by the four Delivery-owned MongoDB collections.

#### Scenario: Existing Delivery state is copied
- **WHEN** the maintenance-window migration copies MongoDB state to PostgreSQL
- **THEN** deliveries, drivers, simulator-dispatch work, and driver-transition records retain their identifiers and semantically equivalent values

#### Scenario: Migration verification fails
- **WHEN** record counts or required identity/state checks do not match between source and target
- **THEN** cutover is blocked and Delivery Service does not start against the incomplete target

#### Scenario: Migration is retried
- **WHEN** an interrupted migration is rerun before cutover
- **THEN** it does not create duplicate records or overwrite conflicting target state without reporting the conflict

### Requirement: Transactional behavior and restart recovery are preserved
PostgreSQL persistence MUST preserve atomic state changes, idempotent callbacks, and restart recovery for persisted simulator-dispatch and driver-transition work.

#### Scenario: Process restarts with pending simulator dispatch
- **WHEN** Delivery Service restarts with pending or leased simulator-dispatch work
- **THEN** it resumes retry processing from the persisted attempt, lease, and deadline state without creating duplicate work

#### Scenario: Replayed driver transition arrives
- **WHEN** Delivery Service receives a previously applied transition ID again
- **THEN** it returns the equivalent prior outcome without applying the state transition twice
