# Design

## Context

Delivery currently persists four MongoDB collections: deliveries, drivers, simulator-dispatch work, and driver-transition records. Assignment changes the driver, delivery, and dispatch work in one MongoDB transaction; simulator state transitions update a driver and record the transition transactionally. The Order Services already use PostgreSQL with JDBC and Flyway.

## Goals / Non-Goals

**Goals:**
- Keep PostgreSQL as the only authoritative Delivery store after cutover.
- Preserve existing identifiers, idempotency, lease/retry behavior, deadlines, and transactional boundaries.
- Make the migration verifiable and safe to retry before application traffic resumes.

**Non-Goals:**
- Implement location-aware dispatch, offer negotiation, or new delivery statuses.
- Add cross-service database access to Orders; order IDs remain references owned by other services.
- Provide zero-downtime or dual-write migration.

## Decisions

- **Use Spring JDBC and Flyway.** This matches the established Order Service persistence pattern and provides explicit control over SQL constraints and transactional updates without adding an ORM abstraction.
- **Normalize Delivery-owned records into relational tables.** Use text identifiers to preserve Mongo-generated and externally supplied IDs. Keep `order_id` unique but without a foreign key to the Orders databases. Use local foreign keys for driver, delivery, dispatch-work, and transition relationships; keep nullable assignment fields nullable. Add unique constraints and indexes corresponding to the existing event/order/assignment identity and due-work queries.
- **Keep dispatch work and transition deduplication in PostgreSQL.** `simulator_dispatch` is a durable retry queue, not disposable cache: retain status, attempts, next-attempt time, lease expiry/token, and error state. Retain `driver_transitions` as the idempotency record keyed by transition ID. Insert/update these records in the same SQL transaction as their corresponding driver and delivery changes.
- **Use conditional SQL updates and transactions for concurrency.** Preserve state-version checks and atomic assignment/completion behavior. A database constraint or failed conditional update must surface as a conflict/retry outcome, never as a successful partial change.
- **Run an offline, one-shot migration.** Stop Delivery and Courier workers, keep RabbitMQ available to retain unconsumed requests, and back up the source MongoDB volume. Copy all four collections to PostgreSQL without transforming IDs or losing timestamp, nullable, retry, lease, or deadline values. Verify record counts and identities plus critical state fields before enabling PostgreSQL writes. Re-running before cutover may accept identical target rows but must fail on conflicting values.
- **Keep the source recoverable through verification.** Do not delete or mutate the MongoDB source during import. If verification fails, keep Delivery stopped and repair or rerun the migration. Once PostgreSQL has accepted new writes, rollback requires reconciling those writes; otherwise use a forward fix rather than silently switching back to stale MongoDB state.
- **Make driver seeding insert-only.** Startup seeding may add missing initial drivers but must not reset or overwrite migrated driver state.

## Risks / Trade-offs

- [Risk] A migration omits leased dispatch work or a transition record → Enumerate and migrate all four collections, then compare counts and stable identifiers before cutover.
- [Risk] Concurrent application writes produce divergent source and target state → Stop Delivery and Courier for the maintenance window and do not dual-write.
- [Risk] SQL constraints expose pre-existing inconsistent references → Validate source references before insertion and report conflicts without silently dropping records.
- [Risk] A rollback after new PostgreSQL writes loses those writes → Retain a pre-cutover backup and define rollback before resuming; after writes resume, reconcile changes or roll forward.

## Migration Plan

1. Deploy the PostgreSQL schema and migration utility while keeping the legacy MongoDB volume available as a migration source.
2. Stop Delivery and Courier so no assignments, callbacks, or deadline workers mutate source state; RabbitMQ continues buffering unconsumed delivery requests.
3. Back up MongoDB, run the migration, and verify all four collections and critical identities/state.
4. Configure and start Delivery against PostgreSQL, verify readiness and recovery of pending dispatch work, then resume normal stack operation.
5. Keep the MongoDB backup/source available for recovery until PostgreSQL operation is accepted. Remove MongoDB from the standard platform stack; do not delete the retained source volume as part of automatic cutover.

