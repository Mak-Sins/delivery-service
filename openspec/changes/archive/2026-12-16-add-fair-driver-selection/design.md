# Design

## Context

See `proposal.md` for the motivation and `specs/driver-assignment/spec.md` for the required selection behavior. Delivery currently selects the oldest pending delivery for a city, then locks the first GREEN driver without an active assignment ordered by driver ID. Driver reservation, delivery assignment, and simulator-dispatch work are written in one PostgreSQL transaction. Completion also runs transactionally, stores `completed_at`, and recognizes equivalent completion replays. While a driver is GREEN, `state_changed_at` records when the driver entered that state.

## Goals / Non-Goals

**Goals:**
- Rank eligible drivers by daily completed workload without aggregating delivery history for every assignment.
- Keep completion counts consistent with delivery completion and retries.
- Preserve the existing city filter, oldest-pending-delivery order, assignment transaction, and row-locking behavior.

**Non-Goals:**
- Changing simulator or message contracts.
- Adding simulated locations, distance ranking, driver offers, or a new driver state model.
- Retaining daily counts as a reporting or analytics product.

## Decisions

- **Store counts by driver and business date.** Add a PostgreSQL daily-completion table keyed by `(driver_id, completion_date)`, with a nonnegative count. This avoids scanning and grouping the growing `deliveries` table on every selection while preserving the date associated with each completion. An indexed join to this small aggregate is preferred over recalculating counts from delivery history. A counter stored directly on `drivers` was considered, but a date-keyed table handles delayed callbacks and midnight rollover more clearly.
- **Use the completion timestamp as the business-date source.** Convert `completedAt` to an `Europe/Belgrade` local date. During selection, use the local date at assignment time. A late completion callback is credited to the date of its `completedAt`, not the date when the callback is processed.
- **Update the aggregate only on the first successful completion.** Add the daily increment to the existing transaction that changes an assigned delivery to COMPLETED and releases its driver. The existing completed-delivery and replay checks ensure duplicate or conflicting callbacks do not increment the count again. Use an atomic upsert on the driver/date key.
- **Backfill the active business date.** When the new table is introduced, seed it from deliveries already COMPLETED whose `completed_at` falls on the current Europe/Belgrade date. This prevents existing same-day work from being treated as zero when the algorithm is enabled.
- **Rank and lock the candidate in one query.** Keep the city, GREEN, and no-active-assignment filters. Left join the aggregate row for the current business date, treating a missing row as zero, then order by completion count ascending, `state_changed_at` ascending, and driver ID ascending. Lock only the selected driver with `FOR UPDATE SKIP LOCKED`; retain the existing transaction and conditional updates for the driver, delivery, and simulator-dispatch record.
- **Reuse `state_changed_at` as the availability start.** Because the current code updates this timestamp when a driver becomes GREEN, it represents the start of the current available interval. No additional availability timestamp is needed.
- **Preserve pending-delivery ordering.** When several deliveries are pending in a city, continue selecting by `requested_at`, then delivery ID. The fairness rule changes which driver receives that delivery, not which delivery is processed first.

## Risks / Trade-offs

- [Risk] A failed or duplicate completion could corrupt the aggregate → Update it only in the same transaction as the first COMPLETED transition and test rollback and replay cases.
- [Risk] Existing same-day completions could be omitted at rollout → Backfill the current Europe/Belgrade date before enabling ranked selection.
- [Risk] Concurrent assignments can lock the most-preferred driver → Preserve `SKIP LOCKED`; a driver already being assigned is temporarily unavailable to competing transactions, which avoids double assignment while allowing another eligible driver to proceed.
- [Risk] Daily aggregate rows accumulate over time → The table grows with driver-days that have completions rather than individual deliveries; index by date and driver. No historical reporting or retention policy is introduced here.

## Migration Plan

Add a Flyway migration for the daily aggregate table and its key/index, including a one-time backfill for the current Europe/Belgrade date. Deploy the application version that updates the aggregate on first completion and ranks eligible drivers using the aggregate. Roll back by restoring the previous driver ordering; the aggregate table can remain unused, so rollback does not require deleting completion data.
