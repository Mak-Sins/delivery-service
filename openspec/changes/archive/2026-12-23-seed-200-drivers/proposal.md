# Proposal

## Why

The current 20-driver seed pool limits assignment throughput tests: once those drivers are occupied, additional orders remain pending. Expanding the built-in synthetic pool to 200 drivers (40 per city) enables more representative load testing without changing order generation or assignment behavior.

## What Changes

- Increase the stable built-in driver seed set from 20 to 200, with 40 drivers assigned to each of the five existing cities.
- Preserve the existing IDs for `driver-01` through `driver-20` and extend the same stable sequence for the additional drivers.
- Keep seeding idempotent so application restarts or concurrent service instances do not reset existing driver state or deadlines.

## Capabilities

### New Capabilities
- `driver-pool`: Defines the built-in synthetic driver population, its city distribution, stable identities, and non-destructive seeding behavior.

### Modified Capabilities

## Impact

- Delivery Service startup seeding in `DriverSeeder` and its persistence integration tests.
- No API, database schema, dependency, or Docker Compose changes are expected.
