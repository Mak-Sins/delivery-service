# Tasks

## 1. Service foundation

- [ ] 1.1 Scaffold the Java 21 / Spring Boot application and verify the project builds and its focused unit-test suite passes.
- [ ] 1.2 Add validated configuration for MongoDB, RabbitMQ, simulator URLs, timeouts, retry limits, and bounded worker concurrency; verify startup rejects invalid configuration and health/readiness endpoints behave as documented.

## 2. Driver and delivery persistence

- [ ] 2.1 Implement MongoDB driver and delivery documents, unique indexes, city/state and pending-order indexes, and transaction support; verify persistence integration tests run against a replica-set MongoDB.
- [ ] 2.2 Seed 20 stable synthetic driver IDs with four drivers per city using idempotent initialization; verify startup seeds once and does not reset existing driver state or deadlines.

## 3. Delivery event intake

- [ ] 3.1 Implement version 1 `DeliveryRequested` validation and durable RabbitMQ consumption with manual acknowledgment; verify valid messages are acknowledged only after persistence, invalid messages are dead-lettered, and transient database failures remain unacknowledged.
- [ ] 3.2 Implement `orderId` and event-ID idempotency, including conflicting address detection; verify equivalent redelivery creates one delivery and conflicting reuse is dead-lettered.
- [ ] 3.3 Add platform-contract compatibility tests and document the expected event schema and RabbitMQ configuration; verify tests consume the canonical platform fixtures.

## 4. Driver assignment and lifecycle

- [ ] 4.1 Implement city-matched `GREEN` driver claiming and FIFO pending assignment; verify tests cover no-driver pending behavior, a driver becoming available, and concurrent claims that cannot double-assign a driver.
- [ ] 4.2 Implement versioned driver-state transitions and idempotent completion handling; verify tests reject `YELLOW -> RED`, stale transitions, and completion callbacks for unknown assignments.
- [ ] 4.3 Persist assignment completion deadlines and driver transition schedules; verify repository tests retrieve the same deadlines after application restart.

## 5. Courier Simulator coordination

- [ ] 5.1 Implement durable simulator-dispatch work and a bounded HTTP worker with finite timeouts and retry/backoff; verify simulator timeouts retry using unchanged assignment IDs and deadlines without holding RabbitMQ messages open.
- [ ] 5.2 Implement the simulator snapshot and state/deadline HTTP APIs; verify tests cover state versions, idempotent schedule updates, active assignment recovery, and elapsed deadlines.
- [ ] 5.3 Document internal endpoints, response codes, retry behavior, and environment configuration; verify the examples match controller tests.

## 6. Observability and container packaging

- [ ] 6.1 Add health/readiness and Prometheus metrics for event intake, delivery states, driver states, assignment work, HTTP outcomes, and latency; verify the metrics endpoint responds and labels contain no order, driver, or assignment IDs.
- [ ] 6.2 Add a non-root multi-stage Java 21 Dockerfile and `.dockerignore`; verify the image builds and the container becomes healthy with valid external dependencies configured.
- [ ] 6.3 Document local service configuration and the external platform/order-service prerequisites; verify the documented startup and health-check steps work.

## Workflow follow-up

- Coordinate the version-2 order contract and transactional outbox publishers in the platform, Online Order Service, and In-Store Order Service repositories before enabling delivery event publication.
- Add MongoDB, Delivery, Courier Simulator, and Prometheus integration to the platform Compose setup; run end-to-end integration after the Courier Simulator implementation is available.
