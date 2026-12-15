# Proposal

## Why

Delivery Service currently assigns the first available driver in a city and simulates a single completion deadline. It cannot rank drivers by the eight-location map, negotiate offers, or persist the customer-facing stages needed by the planned Notifications Service.

## What Changes

- Consume location-bearing `DeliveryRequested` V2 events after existing V1 outbox messages are drained.
- Select the closest eligible GREEN driver to restaurant location 3 on the eight-location ring, with deterministic tie-breaking and one outstanding offer per driver.
- Add five-second offers, decline-based payout increases, immediate retry loops, and pending-delivery retries when driver capacity returns.
- Replace `PENDING/ASSIGNED/COMPLETED` with persisted customer-facing delivery states and restart-safe trip deadlines.
- Coordinate offer decisions and trip progress with Courier Simulator over internal HTTP.
- Keep notification publishing and the MongoDB-to-PostgreSQL migration outside this change.

## Capabilities

### New Capabilities

- `delivery-dispatch`: dispatch deliveries through location-aware courier offers and persist their customer-facing lifecycle.

### Modified Capabilities

None.

## Impact

Delivery event validation/consumption, driver and delivery persistence behavior, assignment and trip orchestration, internal simulator APIs, and integration tests. Implementation assumes the separately planned PostgreSQL migration has completed; that migration is not an implementation task in this change.
