# Proposal

## Why

Delivery persistence relies on primary-key and unique indexes, foreign keys, and `ON CONFLICT` operations to deduplicate requests and enforce state invariants. A zero-index benchmark mode is needed to measure indexed versus unindexed persistence without silently weakening delivery or driver-transition behavior.

## What Changes

- Add an opt-in benchmark schema with no indexes, including indexes created by primary-key or unique constraints; retain non-indexing checks where compatible.
- Replace index- and constraint-dependent deduplication, upsert, and invariant enforcement in that mode with transaction-safe application logic.
- Preserve the normal profile and schema unchanged.

## Capabilities

### New Capabilities
- `index-free-delivery-persistence`: a benchmark-only, zero-index persistence mode that preserves Delivery Service identity, replay, and state-transition behavior.

### Modified Capabilities
None.

## Impact

Delivery migrations, `DeliveryJdbcRepository`, delivery-request persistence, driver transitions, and persistence integration tests. The mode is restricted to the disposable benchmark database; the existing indexed schema remains the default.
