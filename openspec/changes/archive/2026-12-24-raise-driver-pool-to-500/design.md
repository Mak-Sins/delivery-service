# Design

## Context

`DriverSeeder` currently preserves the legacy IDs and fills each of five cities to 40 drivers. The repository already uses insert-if-absent seeding, so adding drivers can avoid changing persisted state. See `proposal.md` and the `driver-pool` spec delta.

## Goals / Non-Goals

**Goals:**
- Extend the built-in pool to 500 drivers while preserving all existing IDs and city assignments.
- Keep seeding safe to repeat after restarts or database outages.

**Non-Goals:**
- Change assignment, driver-state, delivery-duration, or city-routing behavior.
- Remove persisted drivers or reset the current database.

## Decisions

- Keep `driver-01` through `driver-200` mapped exactly as they are today. Assign the 300 new IDs in five sequential groups of 60, one group per existing city, yielding 100 built-in drivers per city.
- Continue using insert-if-absent persistence. Do not rebalance existing IDs or update any existing driver's row; this preserves state and active assignments across deployment.
- Extend integration coverage for a fresh database and an existing 200-driver database, including preservation of a non-default driver state and active assignment.

## Risks / Trade-offs

- [Risk] A changed ID-to-city formula could silently move existing drivers → Test the complete mapping for IDs 1–200 and the exact 60-ID groups for 201–500.
- [Risk] Reverting the service does not remove the 300 newly persisted rows → Keep rollback non-destructive; older code may ignore the additional IDs, and cleanup requires a separate explicit data operation.

## Migration Plan

Deploy the updated service normally. Startup seeding inserts only missing IDs 201–500. Roll back the application without deleting driver rows; do not reset the delivery database as part of this change.
