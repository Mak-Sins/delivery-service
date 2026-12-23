# Proposal

## Why

Delivery currently measures event processing and simulator HTTP calls, but it does not expose the latency of driver selection, end-to-end assignment, or the database operations on that critical path. Those measurements are needed to establish a baseline before changing indexes or scaling the service.

## What Changes

- Add bounded, Prometheus-histogram-backed timings for driver selection, end-to-end assignment, and selected database operations.
- Reuse existing Delivery metrics and standard Hikari pool metrics where their semantics match; do not add duplicate counters or gauges.
- Defer cache hit/miss metrics until a driver-selection cache exists.
- Keep Grafana dashboard panels and platform-wide optimization views in the follow-up platform change.

Implementation order: implement and deploy this Delivery metrics change before implementing platform dashboard panels that query its new time series.

## Capabilities

### New Capabilities
- `delivery-performance-metrics`: bounded performance measurements for the Delivery assignment path and its database operations.

### Modified Capabilities
None.

## Impact

The change affects Delivery assignment and repository instrumentation, Prometheus metric exposition, and focused tests. It requires no new service dependency or cache. The existing Prometheus endpoint remains the scrape interface; the platform repository will consume the stable metric names in a later dashboard change.
