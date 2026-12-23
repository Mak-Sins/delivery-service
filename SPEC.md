# Delivery Service Specification

## Status

Implementation of this repository's scoped Delivery Service is complete.
Platform and Order Service integration remain workflow follow-ups. This
document describes the service contract; the internal HTTP API and runtime
configuration sections reflect the current application implementation.

## Purpose

The Delivery Service accepts delivery requests from the Order Services, stores
delivery and driver state, assigns an eligible driver in the order's city, and
coordinates simulated driver activity with the Go Courier Simulator.

## Service boundaries

The Delivery Service:

- Is a Java 21 / Spring Boot application in this repository.
- Owns delivery records and the authoritative persisted driver state.
- Uses its own PostgreSQL database; it does not read or write either Order
  Service's PostgreSQL database.
- Consumes delivery-request events from RabbitMQ.
- Communicates with the Courier Simulator using short, bounded HTTP calls.
- Does not expose a customer-facing order status API in this initial scope.

The Courier Simulator is a separate Go application and repository. It must not
connect directly to Delivery's PostgreSQL database.

## Order eligibility and shared contract

The platform's order contract must advance from version 1 to version 2 before
delivery integration is enabled:

- Online orders always use `fulfillmentType: "DELIVERY"`.
- In-store orders specify either `fulfillmentType: "DELIVERY"` or
  `fulfillmentType: "PICKUP"`.
- Delivery orders include `deliveryAddress` with `city`, `streetName`, and
  integer `houseNumber`.
- Pickup orders do not create a Delivery Service request.
- `isPickedUp` and `pickedUpAt` are order pickup lifecycle fields. Pickup
  simulation is not part of this service or the Courier Simulator.

The accepted city values are `Beograd`, `Novi Sad`, `Niš`, `Kragujevac`, and
`Subotica`. Addresses use one of these synthetic street names, with a house
number from 1 through 50:

- Nigrutinova
- Moskrijeva
- Mikrijeva
- Teslina
- Ajnštajnova
- Duleta Pacova
- Maksimova
- Babina
- Dedina
- Ćalova
- Kevina
- Kevina Pantera
- Lebronova

Street and city values are intentionally not required to be geographically
consistent.

### RabbitMQ event

Order Services publish a dedicated, minimal `DeliveryRequested` event from a
transactional outbox. The event contains no order items or unrelated order
fields:

```json
{
  "eventVersion": 1,
  "eventId": "UUID",
  "eventType": "DeliveryRequested",
  "orderId": "UUID",
  "requestedAt": "ISO-8601 timestamp",
  "deliveryAddress": {
    "city": "Beograd",
    "streetName": "Teslina",
    "houseNumber": 17
  }
}
```

The platform repository owns the canonical event schema and fixtures. Each
Order Service writes its delivery outbox record in the same transaction as the
new eligible order. Equivalent idempotent replays do not create another
delivery event. There is no automatic backfill: orders that existed before
this integration and have no outbox event are not sent to Delivery.

The canonical schema and fixtures live in the sibling `food-ordering-platform`
checkout at `contracts/delivery-requested-v1.schema.json` and
`contracts/fixtures/delivery-requested-v1/`. Compatibility tests decode the
canonical valid fixture and verify every canonical invalid fixture is
rejected. Run them with `mvn -B test` from this repository. If the platform
contracts directory is elsewhere, set
`-Dplatform.contracts.dir=<contracts-directory>`; the tests fail explicitly
when the canonical fixture set is unavailable rather than silently using a
local copy.

### RabbitMQ configuration

The service declares durable direct exchanges and durable queues with these
defaults:

| Purpose | Exchange | Routing key | Queue |
| --- | --- | --- | --- |
| Delivery request input | `delivery.events` | `delivery.requested.v1` | `delivery.requests.v1` |
| Dead letters | `delivery.dead-letter` | `delivery.requests.v1` | `delivery.requests.v1.dlq` |

Configure the connection with `RABBITMQ_HOST`, `RABBITMQ_PORT`,
`RABBITMQ_USERNAME`, and `RABBITMQ_PASSWORD`. Override topology names with
`DELIVERY_REQUEST_EXCHANGE`, `DELIVERY_REQUEST_ROUTING_KEY`,
`DELIVERY_REQUEST_QUEUE`, `DELIVERY_DEAD_LETTER_EXCHANGE`,
`DELIVERY_DEAD_LETTER_ROUTING_KEY`, and `DELIVERY_DEAD_LETTER_QUEUE`.
Consumers use manual acknowledgments: valid messages are acknowledged after
PostgreSQL persistence, while invalid or conflicting events are acknowledged
only after confirmed publication to the dead-letter queue. Transient
persistence failures are requeued.

## Functional requirements

### Durable event intake

1. Consume delivery events from a durable RabbitMQ queue with manual
   acknowledgments.
2. Validate the event version, UUIDs, timestamp, city, street name, and house
   number before creating a delivery.
3. Persist a valid event and its initial delivery state before acknowledging
   the RabbitMQ message.
4. Treat RabbitMQ delivery as at-least-once. Deduplicate by `orderId`; a
   duplicate event for the same order and equivalent address must not create
   another delivery. Reuse of an `orderId` with different delivery data is a
   conflict and must be surfaced as a terminal message failure.
5. Route invalid or unsupported events to a dead-letter queue with a stable
   failure reason. Transient database failures must not acknowledge the
   original message.

### Delivery lifecycle and driver assignment

Each delivery has a stable `orderId`, a status, the requested address, and
timestamps. Its initial status is `PENDING`. A delivery becomes `ASSIGNED`
when a driver is atomically claimed and becomes `COMPLETED` after the
simulator's completion callback is accepted.

1. Seed 500 synthetic drivers on an empty database, with stable IDs
   `driver-01` through `driver-500`, distributed evenly among the five cities
   (100 per city). Preserve the existing city assignments for IDs 1–200 and
   assign the additional 300 drivers in groups of 60 per city. Seeding must be
   idempotent and must not reset driver state on application restart.
2. A driver is eligible only when their city matches the delivery city and
   their state is `GREEN`.
3. Claiming a driver must be atomic so concurrent deliveries cannot assign the
   same driver twice. Store the driver transition and delivery assignment
   consistently.
4. If no eligible driver exists, retain the delivery as `PENDING`; do not
   reject or lose it. When a matching driver becomes `GREEN`, assign the
   oldest pending delivery for that city first.
5. Driver state transitions are limited to `RED -> GREEN`, `GREEN -> YELLOW`,
   `YELLOW -> GREEN`, and `GREEN -> RED`. A `YELLOW` driver cannot transition
   directly to `RED`.
6. Assignment is keyed by a stable `assignmentId` and `orderId`. Duplicate
   assignment work must not create another assignment or reset its timer.

The persisted driver states mean:

- `RED`: unavailable for assignment.
- `GREEN`: available for assignment.
- `YELLOW`: assigned to an active delivery.

### Courier Simulator integration

Delivery dispatches simulator work outside the RabbitMQ intake transaction.
The dispatch worker uses bounded concurrency and finite, configurable HTTP
connect and response timeouts. No HTTP request remains open for the duration
of a simulated delivery.

The internal HTTP API is for communication between Delivery and the Courier
Simulator. Timestamps are ISO-8601 instants with a timezone (examples use UTC).
Delivery is the source of truth for persisted driver and assignment state.

#### Delivery to the simulator

Delivery sends `POST /internal/v1/assignments` with `assignmentId`, `orderId`,
`driverId`, and the persisted absolute `completionDueAt`. The simulator must
respond promptly with `202 Accepted`; Delivery does not wait for the simulated
trip to finish. Retries reuse the same assignment ID and all request data,
including the deadline.

#### Simulator to Delivery

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/internal/v1/courier/snapshot` | Recover all driver states and deadlines, plus active assignments and their completion deadlines. |
| `POST` | `/internal/v1/drivers/{driverId}/transitions` | Report a versioned state transition with a stable transition ID. |
| `PUT` | `/internal/v1/drivers/{driverId}/simulation-deadline` | Persist an absolute deadline for the driver's next red/green transition. |
| `POST` | `/internal/v1/assignments/{assignmentId}/complete` | Report completion of the active assignment. |

The snapshot returns `200 OK` with this shape. It includes every driver and
only active (`ASSIGNED`) deliveries. `nextTransitionAt` and
`activeAssignmentId` may be `null`; persisted deadlines are returned unchanged,
including deadlines that have already elapsed.

```json
{
  "drivers": [
    {
      "driverId": "driver-01",
      "city": "Beograd",
      "state": "YELLOW",
      "stateVersion": 4,
      "stateChangedAt": "2026-12-08T10:00:00Z",
      "nextTransitionAt": "2026-12-08T10:00:30Z",
      "activeAssignmentId": "assignment-01"
    }
  ],
  "activeAssignments": [
    {
      "assignmentId": "assignment-01",
      "orderId": "order-01",
      "driverId": "driver-01",
      "completionDueAt": "2026-12-08T10:00:30Z"
    }
  ]
}
```

For `POST /internal/v1/drivers/{driverId}/transitions`, the JSON body is:

```json
{
  "transitionId": "transition-01",
  "expectedState": "RED",
  "expectedStateVersion": 3,
  "targetState": "GREEN",
  "occurredAt": "2026-12-08T10:00:00Z",
  "nextTransitionAt": "2026-12-08T10:01:00Z"
}
```

`nextTransitionAt` is optional. The expected prior state and version must match
the current driver record. Only `RED -> GREEN` and `GREEN -> RED` simulator
transitions are accepted; assignment lifecycle changes `GREEN -> YELLOW ->
GREEN` are performed by Delivery. Reuse of a `transitionId` is idempotent only
when all transition data, including the optional deadline, matches.

For `PUT /internal/v1/drivers/{driverId}/simulation-deadline`, send:

```json
{
  "expectedStateVersion": 4,
  "deadline": "2026-12-08T10:01:00Z"
}
```

The deadline is absolute. Repeating the same deadline with the same current
state version is idempotent; a different deadline cannot replace a schedule
that is already persisted.

For `POST /internal/v1/assignments/{assignmentId}/complete`, send a stable
callback ID and the completion instant:

```json
{
  "completionEventId": "completion-01",
  "completedAt": "2026-12-08T10:00:30Z"
}
```

The callback completes only the matching active assignment. A retry must reuse
the same assignment path, `completionEventId`, and `completedAt`.

#### Response codes

All successful command responses are JSON objects with an `outcome` string.
For example:

```json
{
  "outcome": "APPLIED"
}
```

The controller currently returns:

| Endpoint | HTTP | `outcome` |
| --- | --- | --- |
| Driver transition | `200` | `APPLIED` or `IDEMPOTENT_REPLAY` |
| Driver transition | `404` | `UNKNOWN_DRIVER` |
| Driver transition | `409` | `STALE` or `CONFLICTING_REPLAY` |
| Driver transition | `422` | `REJECTED` (invalid current state or active assignment) |
| Schedule deadline | `200` | `SCHEDULED` or `IDEMPOTENT_REPLAY` |
| Schedule deadline | `404` | `UNKNOWN_DRIVER` |
| Schedule deadline | `409` | `STALE` or `CONFLICTING_SCHEDULE` |
| Schedule deadline | `422` | `REJECTED` (driver cannot be scheduled in its current state) |
| Complete assignment | `200` | `COMPLETED` or `ALREADY_COMPLETED` |
| Complete assignment | `404` | `UNKNOWN_ASSIGNMENT` |
| Complete assignment | `409` | `ASSIGNMENT_MISMATCH` or `CONFLICTING_REPLAY` |

Malformed JSON and requests that fail bean validation return `400 Bad Request`.
The snapshot returns `200 OK`. Delivery's outgoing assignment request is
considered accepted only for `202 Accepted`.

#### Retry behavior

The simulator may retry a command after a connection failure, timeout, or
server error. Because a timeout can happen after Delivery committed the
operation, retries must preserve the stable ID and the original request data.
Equivalent transition and completion retries return a successful replay
outcome; repeating the same deadline is idempotent. `409 STALE` requires a
fresh snapshot and reconciliation. `409 CONFLICTING_REPLAY` or
`CONFLICTING_SCHEDULE` indicates that an ID or schedule was reused with
different data; do not retry it with changed content. `400`, `404`, and `422`
are not transient and require correcting the request or reconciling state.

Delivery's assignment dispatcher accepts only simulator `202` responses.
Connection errors, timeouts, and any other HTTP status are recorded as failed
attempts. Durable work is retried using the same assignment ID and deadline
with exponential backoff, starting at `DELIVERY_RETRY_INITIAL_BACKOFF_MILLIS`
and capped at `DELIVERY_RETRY_MAX_BACKOFF_MILLIS`. After
`DELIVERY_RETRY_MAX_ATTEMPTS` total attempts, the work is marked `EXHAUSTED`;
the assignment remains persisted and is not marked completed.

#### Environment configuration

The following environment variables override the defaults in
`src/main/resources/application.yml`. Credentials shown as local defaults
are for development only; deployments must provide their own secrets.

| Variable | Default | Notes |
| --- | --- | --- |
| `SERVER_ADDRESS` | `0.0.0.0` | HTTP bind address. |
| `SERVER_PORT` | `8080` | HTTP port. |
| `SPRING_DATASOURCE_URL` | None | PostgreSQL JDBC URL for Delivery's dedicated database. |
| `SPRING_DATASOURCE_USERNAME` | None | Application credentials for Delivery's database. |
| `SPRING_DATASOURCE_PASSWORD` | None | Application credentials for Delivery's database; provide through a secret manager or ignored local environment file. |
| `MONGODB_URI` | None | Used only with the `migration` Spring profile to read the legacy MongoDB replica set. |
| `RABBITMQ_HOST` | `localhost` | RabbitMQ hostname. |
| `RABBITMQ_PORT` | `5672` | Valid range: 1–65535. |
| `RABBITMQ_USERNAME` | `guest` | RabbitMQ username. |
| `RABBITMQ_PASSWORD` | `guest` | RabbitMQ password. |
| `DELIVERY_RABBITMQ_PUBLISHER_CONFIRM_TIMEOUT_MILLIS` | `5000` | Publisher confirmation timeout; valid range: 1–120000 ms. |
| `SIMULATOR_BASE_URL` | `http://localhost:8090` | Must be an HTTP or HTTPS URL with a host. |
| `DELIVERY_CONNECT_TIMEOUT_MILLIS` | `2000` | Simulator HTTP connect timeout; valid range: 1–120000 ms. |
| `DELIVERY_RESPONSE_TIMEOUT_MILLIS` | `5000` | Simulator HTTP response timeout; valid range: 1–120000 ms. |
| `DELIVERY_RETRY_MAX_ATTEMPTS` | `5` | Total simulator-dispatch attempts; valid range: 1–20. |
| `DELIVERY_RETRY_INITIAL_BACKOFF_MILLIS` | `1000` | Initial retry delay; valid range: 1–60000 ms. |
| `DELIVERY_RETRY_MAX_BACKOFF_MILLIS` | `30000` | Backoff cap; valid range: 1–300000 ms and not less than the initial delay. |
| `DELIVERY_DISPATCH_ENABLED` | `true` | Set to `false` to disable the outgoing assignment worker. |
| `DELIVERY_WORKER_CONCURRENCY` | `4` | Bounded worker count; valid range: 1–64. |

RabbitMQ exchange, routing-key, and queue overrides are listed in
[RabbitMQ configuration](#rabbitmq-configuration) above.

The 15–40 second assignment duration is selected once when the driver is
assigned. Delivery persists the absolute `completionDueAt` and sends it to the
simulator. The simulator resumes the remaining time from that deadline after a
restart; it must not choose a new duration for an existing assignment.

If the simulator is unavailable or an HTTP request times out, Delivery retains
the assignment and retries dispatch with the same IDs and deadline. It must
not leave the RabbitMQ delivery-request message unacknowledged while waiting
for the simulator. The assignment remains recoverable from PostgreSQL and is
reconciled when the simulator returns.

The simulator persists a chosen state-transition deadline before starting its
timer. For an idle green driver, the first roll is due 60 seconds after the
driver became green; after a non-6 roll, the next roll deadline is five
seconds later. Red-state deadlines are persisted with the transition to
`RED`. The snapshot returns these deadlines so a restarted simulator resumes
the remaining time instead of rolling again.

## Persistence

Use PostgreSQL as the Delivery Service's private, authoritative database.
Flyway creates relational tables for drivers, deliveries, simulator-dispatch
work, and driver-transition records. `order_id` remains an external reference
without a foreign key to either Order Service. Required uniqueness and lookup
constraints include:

- Unique delivery `orderId`.
- Unique assignment ID.
- Unique event ID.
- Driver lookup by city and state.
- Pending deliveries ordered by city and request time.
- Durable retry/lease state for simulator dispatch and unique transition IDs.

Assignment and completion update related records in PostgreSQL transactions.
Conditional updates and relational constraints prevent inconsistent driver,
delivery, and dispatch state.

MongoDB is not required by the normal runtime. The `migration` Spring profile
restores MongoDB access for the explicit one-shot command
`--delivery.migration.execute=true`; the command preserves IDs and persisted
values, rejects conflicting rows, verifies all four collections, and leaves
the source untouched. Follow the [migration runbook](./docs/migrate-delivery-persistence.md)
for backup, verification, cutover, and rollback constraints.

## Observability and packaging

- Expose Spring Boot health/readiness endpoints and Prometheus metrics at
  `/actuator/prometheus`.
- The Prometheus registry reports event-intake outcomes and processing
  latency, delivery counts by lifecycle state, driver counts by state,
  simulator-dispatch work by status, simulator HTTP outcomes, and request
  latency. Outcome and state labels have bounded values; order, driver, and
  assignment IDs are never metric labels.
- Add a Dockerfile and `.dockerignore` in this repository. Run the application
  as a non-root user.
- The platform repository owns Docker Compose integration, PostgreSQL
  provisioning, the migration-only MongoDB profile, RabbitMQ topology, and the
  Prometheus scrape target.

See [README.md](./README.md) for local startup, health checks, container
commands, and platform/order-service prerequisites.

## Acceptance criteria

- A valid delivery event is durably recorded before its RabbitMQ message is
  acknowledged.
- Replayed events for the same order do not create duplicate deliveries;
  conflicting reuse of the order ID is visible and dead-lettered.
- Only a green driver in the matching city can be assigned, and concurrent
  claims cannot assign a driver twice.
- A request with no eligible driver remains pending and is assigned when a
  matching driver becomes green, in pending-time order.
- Simulator HTTP calls are bounded and retried without losing persisted
  assignment state or holding the RabbitMQ intake message open.
- Completion and state-transition retries are idempotent.
- Existing orders without a delivery outbox record are not automatically
  backfilled.

## Explicitly out of scope

- Editing the Order Service repositories or the platform contract and Compose
  files as part of this repository's first specification commit.
- Historical order backfill.
- Pickup simulation and pickup lifecycle updates.
- Real maps, distance calculation, address verification, route optimization,
  payments, customer notifications, or customer-facing delivery tracking.
- Real driver identity data or personal information.
