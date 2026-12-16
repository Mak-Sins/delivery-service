# Tasks

## 1. Daily Completion Persistence

- [x] 1.1 Add a Flyway migration for the per-driver, per-Europe/Belgrade-date completion aggregate and backfill the current business date from existing COMPLETED deliveries; verify schema and backfill behavior with PostgreSQL migration integration tests.
- [x] 1.2 Update the completion transaction to increment the aggregate only when an assignment first becomes COMPLETED; verify duplicate/conflicting callback and transaction rollback cases do not double-count or leave partial state.

## 2. Fair Driver Selection

- [x] 2.1 Update eligible-driver selection to filter by delivery city, GREEN state, and no active assignment, then order by today's completion count, time entered GREEN, and driver ID; verify count, timezone, tie-break, city, and availability cases in PostgreSQL integration tests.
- [x] 2.2 Preserve atomic driver reservation, oldest-pending-delivery ordering, and `SKIP LOCKED` behavior under concurrent requests; verify only one assignment can reserve a driver and unassigned deliveries remain PENDING.

## 3. End-to-End Verification

- [x] 3.1 Add or update an integration test that completes a delivery, then confirms the next assignment follows the daily fairness order; run `mvn -Dtest=DeliveryPostgresSchemaIntegrationTests,DeliveryLifecycleIntegrationTests,DeliveryAssignmentIntegrationTests test`.
