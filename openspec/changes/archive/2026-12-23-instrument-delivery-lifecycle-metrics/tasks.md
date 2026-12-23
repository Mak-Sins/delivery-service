# Tasks

## 1. Lifecycle metric instrumentation

- [x] 1.1 Add `deliveries_completed_total` and increment it only for the first `COMPLETED` outcome; verify first completion, accepted replay, conflicting replay, and mismatch paths with focused tests.
- [x] 1.2 Add `delivery_duration_seconds` and `delivery_waiting_time_seconds` timers using persisted lifecycle timestamps; verify successful assignment/completion, replay, and negative-duration edge cases with focused tests.

## 2. Prometheus exposition and documentation

- [x] 2.1 Enable histogram buckets for the two lifecycle timers and verify `/actuator/prometheus` exposes bucket, count, and sum series for both timers and the completed counter; verify existing metric names remain unchanged.
- [x] 2.2 Document metric meanings, units, lifecycle boundaries, bounded labels, and endpoint inspection in the Delivery README; verify names and labels match emitted metrics.

## 3. Integration verification

- [x] 3.1 Run `mvn test` and verify a controlled assignment/completion scenario produces the completed counter and expected duration/waiting observations while existing Delivery metrics retain their names and meanings.

## Workflow follow-up

- Implement and deploy this Delivery lifecycle metrics change before applying `extend-observability-dashboard` in `food-ordering-platform`.
