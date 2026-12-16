# Proposal

## Why

Delivery currently selects the first available same-city driver by ID, which can repeatedly favor the same drivers instead of balancing completed work. The selection rule should prefer drivers with fewer successful deliveries today while avoiding a per-order aggregation over delivery history.

## What Changes

- Rank eligible drivers by completed deliveries for the Europe/Belgrade calendar date of `completedAt`, then by the longest time in the GREEN state, and finally by driver ID for deterministic ties.
- Maintain per-driver daily completion counts in PostgreSQL, updating them atomically and idempotently when a delivery completes.
- Preserve the existing same-city eligibility, transactional assignment, driver-state transitions, and simulator API.
- Do not add location-based selection or change shared order/event contracts.

## Capabilities

### New Capabilities
- `driver-assignment`: Select and assign eligible drivers using daily workload fairness.

### Modified Capabilities

None.

## Impact

Delivery assignment and completion services, PostgreSQL persistence and migration, and their integration tests. No other service API or message contract needs to change.
