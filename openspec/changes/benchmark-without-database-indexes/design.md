# Design

## Context

See `proposal.md` for motivation and `specs/index-free-delivery-persistence/spec.md` for the behavior contract. The normal schema uses primary-key and unique constraints for entity and event identity, a partial unique index for active driver assignments, foreign keys for cross-table relationships, and `ON CONFLICT` for daily completion counts and driver seeding.

## Goals / Non-Goals

**Goals:**
- Select an explicitly opt-in schema with zero indexes on Delivery application data tables.
- Preserve request deduplication, transition replay handling, assignment invariants, and daily completion behavior without index-backed constraints or upserts.
- Keep normal migrations and persistence behavior unchanged.

**Non-Goals:**
- Remove constraints or indexes from the normal database.
- Change delivery APIs, event contracts, driver-selection policy, or business state transitions.
- Preserve database-enforced foreign-key or uniqueness constraints in the benchmark schema.

## Decisions

- **Use a separate no-index migration location and profile.** Benchmark schema scripts omit primary-key, unique, and foreign-key constraints that create or require indexes. Retain compatible `CHECK` constraints because they do not create indexes. The normal migration location remains the default.
- **Serialize identity-sensitive writes with transaction-scoped locks.** The no-index path locks delivery event/order identities before lookup and insertion, transition IDs before applying transitions, driver IDs before seeding, and driver/date pairs before updating daily completion counts. For operations needing multiple identity locks, acquire them in a stable order. The hash used for advisory locks may collide, which can reduce throughput but cannot allow duplicate writes.
- **Use row locks and conditional updates for lifecycle transitions.** Keep the current transactional and `FOR UPDATE`/conditional-update approach for driver and delivery state. Replace cross-table checks removed with foreign keys by explicit existence and relationship checks in the same transaction. Replace `ON CONFLICT` paths with locked lookup followed by update or insert.
- **Keep the normal persistence path unchanged.** Select alternate migrations and persistence logic only in the explicit no-index benchmark mode.

## Risks / Trade-offs

- [Missing database constraints can expose unhandled write paths] → Audit every unique, foreign-key, and `ON CONFLICT` dependency; test concurrent replays, assignments, transitions, daily counts, seeding, and dispatch writes against the no-index schema.
- [Application validation is more complex and may add lock contention] → Keep the mode benchmark-only, use identity-scoped transaction locks, and compare lock-wait measurements with the indexed baseline.
- [A fresh database may still acquire an index through an overlooked constraint] → Verify zero application-table indexes after migrations and fail the benchmark setup when the check does not pass.

## Migration Plan

1. Add a separate no-index schema location and explicit profile selection, retaining non-indexing checks where they remain valid.
2. Replace index-dependent identity, upsert, and relationship checks in that profile with transaction-scoped locks, lookups, and conditional writes.
3. Add database-backed tests for duplicate delivery requests, transition replay/conflict, assignments, dispatch, driver seeding, and completion-count increments; retain and run normal-profile tests.
4. Start through the platform's isolated no-index environment, verify zero application-table indexes, and run the same controlled benchmark workload.
5. Roll back by omitting the profile; no normal migration or database repair is required.
