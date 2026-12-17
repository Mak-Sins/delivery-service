# Proposal

## Why

The local operations dashboard needs authoritative delivery state to distinguish active deliveries from completed ones. The existing courier snapshot serves the simulator and includes only assigned deliveries, so it should remain unchanged while Delivery exposes a separate read-only dashboard view.

## What Changes

- Add a local read-only delivery activity endpoint for all pending and assigned deliveries and the 30 most recently completed deliveries.
- Include the order ID, delivery city, status, and relevant request, assignment, driver, and completion timestamps/identifiers in each summary.
- Keep the existing courier snapshot contract unchanged.

## Capabilities

### New Capabilities
- `dashboard-delivery-activity`: Read delivery activity for the local operations dashboard.

### Modified Capabilities

None.

## Impact

Adds a read-only API and database queries in Delivery Service. The dashboard will consume this endpoint in a separate `dashboard-fe` change after the service API is available. The endpoint remains local-development-only and does not change delivery assignment, completion, simulator, persistence, or Docker host-binding behavior.
