# Tasks

## 1. Opt-in zero-index schema

- [ ] 1.1 Add a separate no-index migration location and explicit benchmark profile for all Delivery application tables without primary-key, unique, or foreign-key constraints that create or require indexes; retain compatible checks and verify zero application-table indexes in a fresh benchmark database.
- [ ] 1.2 Document how to select the disposable benchmark profile and test that normal startup still uses the existing indexed migrations.

## 2. Preserve identity and lifecycle invariants

- [ ] 2.1 Replace no-index delivery-request deduplication and driver-transition identity checks with transaction-safe locked lookup/write behavior; verify equivalent replays, conflicting IDs, and concurrent requests in database-backed integration tests.
- [ ] 2.2 Replace no-index daily-completion and driver-seeding upserts, and enforce assignment, dispatch, and cross-table lifecycle relationships in application transactions; verify counts, references, and state invariants under duplicate and concurrent operations.
- [ ] 2.3 Run the full service test suite in both normal and no-index profiles; verify existing normal-profile behavior and metrics remain unchanged.
