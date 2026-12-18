# Design

## Context

See `proposal.md` for motivation and `specs/dashboard-delivery-activity/spec.md` for the response contract. Delivery records already persist `PENDING`, `ASSIGNED`, and `COMPLETED` status, delivery city, assignment data, and lifecycle timestamps in PostgreSQL. The simulator's existing snapshot is exposed through an internal controller and is also consumed by the courier simulator.

## Goals / Non-Goals

**Goals:**
- Keep dashboard reads separate from simulator synchronization.
- Return enough persisted delivery data to display active work and recent completions without loading full order payloads.
- Keep queries read-only and bounded for completed history.

**Non-Goals:**
- Change delivery lifecycle transitions, assignment policy, or persistence schema.
- Add order-product data to Delivery Service or replace the existing courier snapshot.

## Decisions

- Add a separate `GET /internal/v1/dashboard/deliveries` endpoint and response DTO. Reusing the simulator snapshot would couple dashboard display needs to the simulator's contract; a dashboard-specific read model keeps both consumers stable.
- Query all `PENDING` and `ASSIGNED` records as active, ordered by request time and order ID. Query only the newest 30 `COMPLETED` records by completion time and order ID. The existing delivery table retains completed rows, so no additional history store or migration is needed.
- Return concise summaries with order ID, delivery city, lifecycle status, request/assignment/completion times, and assigned driver ID where applicable. Keep the existing snapshot unchanged; the dashboard can continue using its existing driver data and assignment snapshot to show the order currently assigned to each driver.
- Implement the endpoint as a read-only transactional query. Do not add a separate cache or endpoint-specific database.
- Apply the three backend API changes before the dashboard UI change. The Delivery, Online Order, and In-Store Order changes are independent of one another; the dashboard depends on their APIs being available.

## Risks / Trade-offs

- **[Risk] An unusually large pending backlog can produce a large active response** → Return every active delivery as required, use a projection rather than full entities, and keep completed history capped at 30.
- **[Risk] Dashboard and simulator data can refresh at different instants** → Treat each response as a read-only snapshot and display the latest successful data without implying a cross-service transaction.
- **[Risk] Local development proxy could be mistaken for a public API** → Keep the route under the existing internal API namespace and preserve loopback-only host bindings.

## Migration Plan

No database migration is required. Deploy Delivery Service with the new endpoint before enabling the dashboard UI that consumes it. Rollback consists of reverting the endpoint change; existing simulator routes and persisted delivery data remain unaffected.
