# Design

## Context

See `proposal.md` for motivation and `specs/delivery-lifecycle-metrics/spec.md` for the behavior contract. Delivery already records event intake, assignment latency, database-query latency, and state gauges. Completion is handled by `DeliveryCompletionService`, while assignment timestamps are created in `DeliveryAssignmentService`.

## Goals / Non-Goals

**Goals:**
- Count first-time completed deliveries without counting completion replay.
- Record physical delivery duration from assignment to completion.
- Record assignment waiting time from request to assignment.
- Reuse existing request, pending, and failure series rather than adding duplicate raw metrics.

**Non-Goals:**
- Add physical courier failure states or API behavior.
- Add driver total gauges; derive those from the existing driver-state gauge in the platform dashboard.
- Add cache metrics or container exporters.

## Decisions

- **Count only first completion.** Increment `deliveries_completed_total` after `DeliveryCompletionService` returns `COMPLETED`. Do not increment for `ALREADY_COMPLETED`, conflicting replay, unknown assignment, or mismatch outcomes.
- **Use persisted lifecycle timestamps.** Record `delivery_duration_seconds` from the persisted `assignedAt` to the persisted `completedAt` of the first completion. Record `delivery_waiting_time_seconds` from the persisted `requestedAt` to the persisted `assignedAt` of a successful assignment.
- **Record waiting time only after successful assignment.** The assignment transaction returns `ASSIGNED` only after driver, delivery, and dispatch updates succeed. Observe waiting time after that successful result, not for no-work, no-driver, retry, or failure paths.
- **Use Micrometer timers and a counter.** Publish `deliveries_completed_total`, `delivery_duration_seconds`, and `delivery_waiting_time_seconds` through the existing Prometheus registry. The timers use histogram buckets for percentile queries.
- **Reuse existing derived sources.** Delivery requests are derived from `delivery_event_intake_total`, pending deliveries from `delivery_delivery_state{state="PENDING"}`, and failed assignment attempts from `delivery_assignment_duration_seconds_count{outcome="error"}`. No duplicate raw metric families are added.
- **Keep labels empty.** The new counter and timers do not add order, delivery, assignment, driver, city, or SQL labels.

## Risks / Trade-offs

- **Completion can be replayed with the same event** → Increment only on the `COMPLETED` outcome and verify replay tests.
- **Persisted timestamps can be inconsistent** → Observe only after successful persistence and reject negative durations in tests.
- **Assignment retries can make waiting-time boundaries confusing** → Observe only the terminal successful assignment and document that this is request-to-assignment waiting, not total assignment-call latency.
- **Failed delivery semantics may be interpreted as physical failure** → Name dashboard views as failed assignment attempts and keep physical courier failure out of scope.

## Migration Plan

This is additive instrumentation with no API, database-schema, or behavior migration. Deploy the Delivery image containing these meters before the platform dashboard change uses the new series. Roll back the Delivery image if the endpoint or metrics overhead is unacceptable; no data migration is needed.
