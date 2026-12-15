# Proposal

## Why

Delivery's authoritative workflow records are stored in MongoDB even though deliveries relate orders to drivers and require atomic state changes across delivery, driver, and dispatch work. Moving this state to PostgreSQL gives the service explicit relational constraints and preserves those multi-record transactions before the planned location-aware dispatch algorithm is implemented.

## What Changes

- Replace MongoDB persistence with PostgreSQL for deliveries, drivers, simulator dispatch work, and driver transition records.
- Preserve event/order idempotency, assignments, retry leases, transition history, and persisted deadlines across a coordinated maintenance-window migration.
- Use schema migrations and a dedicated Delivery database connection, following the platform's existing PostgreSQL/JDBC/Flyway conventions.
- Keep order IDs as service-boundary references; do not introduce a database dependency on another service's order database.
- Keep delivery routing, courier-offer behavior, and the new location-aware algorithm outside this migration.

## Capabilities

### New Capabilities

- `delivery-persistence`: Durable relational storage and safe migration of Delivery-owned workflow state.

### Modified Capabilities

None.

## Impact

Delivery persistence models and repositories, transactional assignment and transition handling, simulator-dispatch retries, database dependencies/configuration, migration tooling, readiness checks, and persistence/restart tests. The platform Compose configuration and migration instructions are covered by a coordinated change in the platform repository.
