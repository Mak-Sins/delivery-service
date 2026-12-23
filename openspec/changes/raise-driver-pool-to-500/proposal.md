# Proposal

## Why

The current 200-driver pool can become the throughput bottleneck during high-rate order runs, leaving little headroom to distinguish normal processing from overload. Expanding the synthetic pool to 500 provides a more representative 50x test while preserving existing persisted driver state.

## What Changes

- Seed 500 stable synthetic drivers, evenly distributed as 100 per existing city.
- Preserve all existing driver IDs and city assignments, adding only missing IDs.
- Keep seeding idempotent so restarts do not reset driver state or active assignments.

## Capabilities

### New Capabilities
- `driver-pool`: Defines the stable size, identity, city distribution, and idempotent seeding behavior of the built-in driver pool.

### Modified Capabilities
- None.

## Impact

Affected code and integration tests in `DriverSeeder` and delivery persistence, plus any driver-count documentation in this repository. Existing persisted drivers remain unchanged; the service only adds the 300 new drivers.
