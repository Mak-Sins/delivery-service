# Delivery Service Specification

## Status

Ready for review. This document defines the first implementation scope for the
Delivery Service repository; no application code is included.

## Purpose

The Delivery Service accepts delivery requests from the Order Services, stores
delivery and driver state, assigns an eligible driver in the order's city, and
coordinates simulated driver activity with the Go Courier Simulator.

## Service boundaries

The Delivery Service:

- Is a Java 21 / Spring Boot application in this repository.
- Owns delivery records and the authoritative persisted driver state.
- Uses MongoDB for its own data; it does not read or write either Order
  Service's PostgreSQL database.
- Consumes delivery-request events from RabbitMQ.
- Communicates with the Courier Simulator using short, bounded HTTP calls.
- Does not expose a customer-facing order status API in this initial scope.

The Courier Simulator is a separate Go application and repository. It must not
connect directly to MongoDB.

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
MongoDB persistence, while invalid or conflicting events are acknowledged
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

1. Seed 20 synthetic drivers on an empty database, with stable IDs
   `driver-01` through `driver-20`, distributed as evenly as possible among
   the five cities. Seeding must be idempotent and must not reset driver state
   on application restart.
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

The initial internal API contract is:

- Delivery calls `POST /internal/v1/assignments` with the stable assignment ID,
  order ID, driver ID, and persisted completion deadline. The simulator
  responds promptly with `202 Accepted`.
- The simulator reports completion to
  `POST /internal/v1/assignments/{assignmentId}/complete`.
- The simulator reports driver state transitions to
  `POST /internal/v1/drivers/{driverId}/transitions`, including a stable
  transition ID, occurrence time, expected state version, and any next
  transition deadline.
- The simulator persists a selected red/green simulation deadline through
  `PUT /internal/v1/drivers/{driverId}/simulation-deadline` before waiting for
  its timer. The request includes the expected state version and deadline.
  Repeating the same schedule is idempotent; stale schedules are rejected.
- On startup or reconnection, the simulator calls
  `GET /internal/v1/courier/snapshot` to reconcile current driver states,
  pending transition deadlines, and active assignments.

Delivery is the source of truth for persisted state. Assignment and transition
requests are idempotent. A repeated ID with equivalent content succeeds
without repeating the transition; reuse with conflicting content returns a
conflict. A duplicate completion callback is harmless. Stale transitions must
not overwrite a newer driver state or change an assigned driver from `YELLOW`.

The 15–40 second assignment duration is selected once when the driver is
assigned. Delivery persists the absolute `completionDueAt` and sends it to the
simulator. The simulator resumes the remaining time from that deadline after a
restart; it must not choose a new duration for an existing assignment.

If the simulator is unavailable or an HTTP request times out, Delivery retains
the assignment and retries dispatch with the same IDs and deadline. It must
not leave the RabbitMQ delivery-request message unacknowledged while waiting
for the simulator. The assignment remains recoverable from MongoDB and is
reconciled when the simulator returns.

The simulator persists a chosen state-transition deadline before starting its
timer. For an idle green driver, the first roll is due 60 seconds after the
driver became green; after a non-6 roll, the next roll deadline is five
seconds later. Red-state deadlines are persisted with the transition to
`RED`. The snapshot returns these deadlines so a restarted simulator resumes
the remaining time instead of rolling again.

## Persistence

Use MongoDB as the Delivery Service's private database. Model drivers and
deliveries as service-owned documents. Required uniqueness and lookup
constraints include:

- Unique delivery `orderId`.
- Unique assignment ID.
- Unique event ID.
- Driver lookup by city and state.
- Pending deliveries ordered by city and request time.

Assignment must keep the driver claim and delivery record consistent. Use a
MongoDB replica set for local development if multi-document transactions are
used. Conditional atomic updates must prevent assignment to a driver who is no
longer `GREEN`.

## Observability and packaging

- Expose Spring Boot health/readiness endpoints and Prometheus metrics.
- Include metrics for event intake outcomes, pending/assigned/completed
  deliveries, driver counts by state, assignment attempts, simulator HTTP
  outcomes, and processing latency. Do not use order, driver, or assignment
  IDs as metric labels.
- Add a Dockerfile and `.dockerignore` in this repository. Run the application
  as a non-root user.
- The platform repository owns Docker Compose integration, MongoDB
  configuration, RabbitMQ topology, and the Prometheus scrape target.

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
