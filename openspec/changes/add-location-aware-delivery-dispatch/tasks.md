# Tasks

## 1. Event and Persisted State

- [ ] 1.1 Add V2 event validation/consumption and V2 RabbitMQ topology, reject late V1 events after the documented drain, and add listener tests for valid, invalid, and duplicate events.
- [ ] 1.2 Extend the post-migration relational delivery/driver records with simulated locations, customer status, dispatch/trip stages, decline/payout data, offer identity, and deadlines; verify persistence constraints and restart restoration with repository tests.

## 2. Location-Aware Offers

- [ ] 2.1 Implement same-city eligibility, circular distance to restaurant location 3, deterministic driver-ID tie-breaking, busy-driver skipping, and pending-delivery retries; add tests for ring wrap, ties, and no eligible drivers.
- [ ] 2.2 Implement stable persisted offers, one open offer per driver, five-second expiry, decline counting, 30-percent payout tiers with two-decimal rounding, and immediate retry loops; verify timeout, duplicate callback, all-decline, and concurrency cases.

## 3. Trip Lifecycle and Simulator Contract

- [ ] 3.1 Extend the internal HTTP API and snapshots for offers, location, active trip stages, deadlines, and idempotent progress callbacks; verify request validation, stale outcomes, and transport retry behavior with API integration tests.
- [ ] 3.2 Implement persisted customer statuses and stage transitions from acceptance through pickup, near-destination, delivery, and the five-second drop-off release; run lifecycle/recovery tests proving deadlines and status changes resume without duplication.
- [ ] 3.3 Add an integration test covering a V2 delivery event through offer acceptance, trip progress, DELIVERED status, and driver release; run the focused Delivery integration suite.
