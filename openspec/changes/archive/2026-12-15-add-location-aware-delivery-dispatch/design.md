# Design

## Context

Delivery Service currently consumes event V1, stores delivery and driver state in MongoDB, assigns the first GREEN driver by ID, and persists one assignment-completion deadline. The Courier Simulator uses Delivery snapshots and idempotent callbacks to recover timers. See `proposal.md` and `specs/delivery-dispatch/spec.md`.

## Goals / Non-Goals

**Goals:**
- Keep Delivery Service authoritative for driver locations, offers, delivery status, and trip deadlines.
- Make selection, offers, and every customer-facing transition safe under duplicate messages, callbacks, and restarts.
- Keep city/address data intact while using only city and simulated ring location for dispatch.

**Non-Goals:**
- Publishing notification events or implementing the Notifications Service.
- Adding a real map, customer cancellation, payout caps, or offer-security mechanisms.
- Performing the MongoDB-to-PostgreSQL migration in this change.

## Decisions

- **Cut over on event V2 only.** Bind the Delivery consumer to `delivery.requested.v2`; V2 adds `simulatedLocation`. Drain V1 publisher outboxes and broker queues before switching. After cutover, reject V1 events to the DLQ with an unsupported-version reason. Never infer a simulated destination from street or house number.
- **Keep customer state separate from dispatch state.** Persist `deliveryStatus` as PENDING, PREPARING, OUT_FOR_DELIVERY, NEAR_DESTINATION, or DELIVERED. Persist internal `dispatchStage`/`tripStage`, current offer, assignment, deadline, decline count, and payout separately. Store `statusChangedAt` with each customer-status transition so a future Notifications Service can read the current state; do not add notification publishing now.
- **Persist simulated locations on drivers and deliveries.** RED drivers have no location; GREEN drivers have a location from 1 through 8; YELLOW drivers retain their current route location. Keep city as the eligibility partition. Preserve physical address fields but do not use street or house number in distance calculations.
- **Rank by ring distance to restaurant.** Use `distance(a,b) = min(abs(a-b), 8-abs(a-b))`. Since every candidate must travel to restaurant location 3 and then to the same destination, the destination leg is equal across candidates; order eligible drivers by distance to 3, then lexicographically by driver ID.
- **Represent one current offer durably.** Persist a UUID offer ID, driver, offered payout, and expiry before calling Courier Simulator. Skip any driver with an open offer or active delivery. On a decline/expiry, persist the decline, clear the transient offer, and immediately try the next eligible driver. If all eligible drivers decline, immediately begin another loop; if none are currently eligible, keep the delivery PENDING and retry when capacity returns. Retain the accepted offer ID on the active delivery for callback idempotency, then clear the transient offer record.
- **Calculate payout from the per-delivery decline count.** Use `200 × 1.30^floor(declineCount / 2)` RSD, rounded to two decimal places using HALF_UP. A five-second timeout counts as one decline; after each second decline the next offer uses the next payout tier. There is no maximum.
- **Use the following persisted trip stages.** Acceptance sets PREPARING and reserves the driver as YELLOW. The courier waits 10–20 seconds at its current location, travels to location 3 at 15 seconds per ring edge, waits five seconds for pickup, then sets OUT_FOR_DELIVERY. Travel to the destination takes 15 seconds per edge; set NEAR_DESTINATION at the first reached ring location one edge away and DELIVERED on arrival. Keep the driver YELLOW for five seconds after delivery, then set it GREEN at the destination and retry pending work.
- **Extend the existing internal HTTP/reconciliation boundary.** Delivery sends offers to the simulator with a stable offer ID, delivery/order ID, driver ID, payout, and expiry. The simulator reports an offer response and trip-progress callbacks with stable IDs, event times, expected state versions, and next deadlines. Extend snapshots to include simulated location and active offer/trip stage/deadline. Delivery acknowledges identical replays, rejects stale transitions, and remains the source of truth.
- **Recover deadlines from persisted state.** Persist the offer expiry and each trip-stage deadline before dispatching timer work. On restart, re-arm the same deadlines and identifiers. Retry HTTP delivery using the same stable identifiers; never create a fresh offer or repeat a completed status transition just because a callback was lost.

## Risks / Trade-offs

- [Risk] Event V1 messages remain after cutover → Drain both Order Service outboxes and the V1 queue before switching; unsupported late V1 events are dead-lettered rather than assigned an invented location.
- [Risk] Offer expiry and simulator response race at five seconds → Treat a response timestamp at or before the persisted expiry as valid; only a response after expiry loses to timeout processing.
- [Risk] A service restart occurs between simulator action and acknowledgement → Use stable offer/progress IDs and expected state versions; reconcile from Delivery snapshots before resuming timers.
- [Risk] Currency rounding changes as the payout grows → Round each offered payout to two decimal places with HALF_UP and test the decline tiers.
- [Risk] The relational migration changes persistence ownership and schema → Complete it as a separate prerequisite before implementing this algorithm; keep this change's data model described semantically rather than prescribing migration work.

## Migration Plan

Complete the separate MongoDB-to-PostgreSQL migration for deliveries and drivers first. Then drain V1 outboxes and broker queues, deploy the V2 contract and compatible Order Services/consumer configuration, and enable V3 delivery submissions. Keep the old implementation available until V1 traffic is drained. Roll back by stopping V3 generation, draining V2 messages, and restoring V1 routing/consumption only after the prior consumer is ready.

<!-- Prerequisite reminder: Before implementing this algorithm, migrate deliveries and drivers from MongoDB to PostgreSQL. This prerequisite is intentionally not an implementation task in this change. -->
