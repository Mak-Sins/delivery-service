# Tasks

## 1. Assignment and query instrumentation

- [x] 1.1 Add driver-selection and end-to-end assignment timers with the specified bounded outcomes; verify successful selection, no-candidate, no-pending-work, retry, and failure paths with focused tests.
- [x] 1.2 Add database-operation timers for the assignment hot path with a fixed operation allowlist and success/error outcomes; verify the operation set and that identifiers or SQL text never become labels.

## 2. Prometheus exposition and documentation

- [x] 2.1 Enable histogram buckets for the three new timers and verify `/actuator/prometheus` exposes their bucket, count, and sum series; verify the standard Hikari pending-connections metric is present without a duplicate custom gauge.
- [x] 2.2 Document metric meanings, units, bounded labels, and how to inspect the Prometheus endpoint in the Delivery README; verify names and labels match the emitted metrics.

## 3. Integration verification

- [x] 3.1 Run `mvn test` and verify a controlled assignment scenario produces the expected latency and query measurements while existing Delivery metrics retain their current names and meanings.

## Workflow follow-up

- Implement and deploy this Delivery metrics change before applying the `organize-observability-dashboard` change in `food-ordering-platform`.
