# Design

## Context

Delivery already records event-processing and simulator-HTTP timers plus gauges for delivery, driver, and dispatch states. Assignment runs in a PostgreSQL transaction, locks a pending delivery and an available driver, updates both records, and inserts simulator dispatch work. Transient transaction failures can retry the operation. The service already exports Micrometer metrics through its Prometheus Actuator endpoint.

## Goals / Non-Goals

**Goals:**
- Measure driver selection, the full assignment operation, and named database operations on the assignment path.
- Publish histogram buckets so Prometheus can derive latency quantiles.
- Reuse standard Hikari pool metrics and keep metric labels bounded.
- Preserve the behavior and meaning of existing metric families.

**Non-Goals:**
- Change assignment selection, locking, retries, indexes, or database schema.
- Add a cache or emit cache hit/miss metrics before one exists.
- Add Grafana panels, container exporters, or business-volume counters in this change.

## Decisions

- **Use distinct timing boundaries.** `driver_selection_duration_seconds` measures each available-driver selection query, including database lock wait. `delivery_assignment_duration_seconds` measures one call to the assignment service from entry through its terminal result, including transaction retries. Query timers remain separate so selection latency can be distinguished from total assignment latency.
- **Limit query timings to the assignment hot path.** `db_query_duration_seconds` records the pending-delivery lookup, available-driver lookup, driver and delivery updates, and dispatch insert. Its `operation` label uses a fixed set of operation names; SQL text is never a label.
- **Use bounded outcome labels.** Driver selection uses `selected`, `no_available_driver`, or `error`; assignment uses `assigned`, `no_pending_delivery`, `no_available_driver`, or `error`; database operations use `success` or `error`. No order, driver, assignment, or city value is attached to a series.
- **Use Micrometer timers with Prometheus histogram buckets.** The Prometheus names are `driver_selection_duration_seconds`, `delivery_assignment_duration_seconds`, and `db_query_duration_seconds`. Their buckets, counts, and sums support percentile and rate queries; no separate percentile metric or duplicate assignment counter is needed.
- **Reuse datasource pool instrumentation.** Verify that the existing Hikari datasource binding exposes `hikaricp_connections_pending`. If it does not, enable the standard Micrometer pool binding rather than registering a second custom gauge.
- **Keep existing metrics intact.** Event processing, simulator HTTP, dispatch outcome, and state metrics retain their current meanings. Cache hit/miss counters remain deferred until a cache is introduced.

## Risks / Trade-offs

- **Histogram cardinality and scrape cost** → Use only the fixed operation and outcome labels and enable histograms only for the three required timers.
- **Low or absent traffic produces sparse quantiles** → Validate metric exposition with tests and use a controlled assignment workload for performance comparisons; do not interpret an empty histogram as zero latency.
- **Nested timings may be mistaken for additive durations** → Document that database/query and driver-selection observations are subsets of the full assignment duration.
- **Datasource pool metric may already be bound automatically** → Verify the Prometheus endpoint before changing configuration and avoid custom duplicate meters.

## Migration Plan

This is additive instrumentation with no API, database, or assignment-behavior migration. Keep existing metric names and labels unchanged. Deploy the Delivery image containing these metrics before the platform dashboard change that queries the new series. If the new meters cause unexpected overhead or exposition problems, roll back the Delivery image; no persisted data migration is required.
