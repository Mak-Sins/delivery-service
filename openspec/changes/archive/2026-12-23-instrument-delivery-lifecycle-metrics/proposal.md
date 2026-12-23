# Proposal

## Why

The current Delivery metrics cover assignment performance and state gauges, but they do not expose a completed-delivery counter or the physical delivery and assignment-wait durations required for the remaining mentor metrics.

## What Changes

- Add `deliveries_completed_total`, incremented only when a delivery transitions to completed for the first time.
- Add `delivery_duration_seconds`, measured from assignment to completion.
- Add `delivery_waiting_time_seconds`, measured from request to assignment.
- Preserve existing `delivery_event_intake_total`, `delivery_delivery_state`, and `delivery_assignment_duration_seconds` as the sources for delivery requests, pending deliveries, and failed assignment attempts.
- Keep driver totals derived from the existing `delivery_driver_state` gauge in the platform dashboard rather than duplicating raw driver gauges.
- Define failed deliveries as failed assignment attempts because this service has no persisted `FAILED` delivery status; physical courier failure remains out of scope.

## Capabilities

### New Capabilities

- `delivery-lifecycle-metrics`: Prometheus-visible completion, physical-duration, and waiting-time measurements for Delivery lifecycle events.

### Modified Capabilities

None.

## Impact

- Delivery completion instrumentation and focused lifecycle tests.
- Prometheus endpoint exposition and Delivery README documentation.
- No API, database schema, assignment behavior, or cache changes.
- The platform dashboard change will consume these series and derive the remaining driver and delivery views.
