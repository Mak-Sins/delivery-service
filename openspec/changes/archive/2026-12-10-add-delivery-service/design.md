# Design

## Context

The Delivery repository is a newly initialized Git repository with no
application code. The existing platform uses RabbitMQ for order submission,
Spring Boot for Java services, and Prometheus for metrics. The canonical order
contract is currently version 1 and has no delivery address or fulfillment
fields. See `proposal.md` for motivation and
`specs/delivery-dispatch/spec.md` for the required behavior.

## Goals / Non-Goals

**Goals:**

- Keep delivery and driver data owned by this service.
- Accept delivery work asynchronously and persist it before acknowledging
  RabbitMQ.
- Prevent duplicate deliveries and concurrent assignment of the same driver.
- Keep HTTP calls to the Courier Simulator short, bounded, and recoverable.
- Make active timers resumable after a simulator restart.

**Non-Goals:**

- Changing the existing order flow from Client through Router to either Order
  Service.
- Implementing the version-2 order contract, Order Service outbox publishers,
  or platform Compose changes in this repository.
- Processing historical orders that have no delivery-request event.
- Pickup simulation, customer-visible status, maps, or real dispatching.

## Decisions

### Separate minimal event from the order payload

Order Services publish a version 1 `DeliveryRequested` event from a
transactional outbox. The event carries only `eventVersion`, `eventId`,
`eventType`, `orderId`, `requestedAt`, and `deliveryAddress` (`city`,
`streetName`, `houseNumber`). The platform repository owns its canonical
schema and fixtures. Items and unrelated order fields are not copied into the
delivery event.

This keeps Delivery independent of the full order payload and limits the
amount of order data crossing the service boundary. The event is written in
the same database transaction as a newly accepted eligible order. The
publisher uses at-least-once delivery; Delivery deduplicates by `orderId`.
Equivalent order replays do not generate another event. Existing orders are
not backfilled.

The compatible order contract is version 2: online orders require delivery;
in-store orders select delivery or pickup; delivery orders include a
structured address. Pickup orders do not produce this event.

### Persist before acknowledging RabbitMQ

Use a durable versioned delivery-request queue and manual acknowledgments.
Validate the event before persistence. Persist a new request and its initial
state before acknowledging it. Duplicate equivalent events are acknowledged
without creating another delivery. Invalid or conflicting events go to a
dead-letter queue with a stable failure reason. A transient MongoDB failure
does not acknowledge the source message.

The message consumer does not wait for the Courier Simulator. After the
delivery is durable, a separate bounded worker dispatches simulator work.

### Use MongoDB as the private delivery store

MongoDB stores driver documents, delivery documents, and durable simulator
dispatch work. Driver documents include the city, current state, state
version, state-change timestamp, next transition deadline, and active
assignment ID. Delivery documents include the order and event IDs, address,
status, request and assignment timestamps, assigned driver, and completion
deadline.

Create unique indexes for delivery `orderId`, assignment ID, and event ID.
Index drivers by city/state and pending deliveries by city/request time.
Assignment uses a conditional update that only claims a same-city `GREEN`
driver. Persist the delivery assignment and driver transition consistently;
when this spans documents, use a MongoDB transaction. Local Compose must run
MongoDB as a single-node replica set to support transactions.

The collection documents only synthetic driver IDs (`driver-01` through
`driver-20`) and no real personal information. Seed four drivers per city.
Use stable IDs and idempotent initialization so a restart never resets state.

### Retain unmatched deliveries and assign in city order

Create each valid delivery as `PENDING`. Select a green driver only in the
matching city. If no eligible driver exists, retain the request. When a driver
becomes green, claim the oldest pending request in that city. MongoDB's
conditional claim protects against concurrent consumers and state changes.

The initial matching algorithm does not use street-level distance, maps, or
route optimization.

### Make simulator dispatch durable and bounded

Persist the assignment and a simulator-dispatch work item before calling the
Courier Simulator. A worker sends `POST /internal/v1/assignments` with stable
assignment/order/driver IDs and an absolute `completionDueAt`; a successful
response is a prompt `202 Accepted`, not a connection held open for a trip.
Delivery selects the random 15–40 second duration once and stores its deadline
before dispatch. Retries reuse the same data and cannot restart the timer.

Use bounded worker concurrency and finite configurable connect/response
timeouts. A timeout is ambiguous: the simulator may already have accepted the
assignment. Retrying the same assignment ID is therefore required and safe.
Exhausted dispatch attempts remain visible and recoverable; they must not
silently mark the delivery complete.

The simulator calls Delivery's completion and driver-transition endpoints.
Delivery validates expected state versions and transition IDs, so stale or
duplicate callbacks cannot regress a driver or complete another assignment.
When no driver is available, a delivery remains `PENDING`; when a driver
becomes green, assignment resumes without polling MongoDB from the simulator.

### Persist deadlines and reconcile on simulator startup

Delivery is the source of truth for driver and delivery state. Driver
transition deadlines and assignment `completionDueAt` timestamps are stored
as absolute times. The simulator registers each selected red/green deadline
with Delivery before waiting on its local timer.

On startup or reconnection, the simulator makes one snapshot request to
`GET /internal/v1/courier/snapshot`. The response contains driver states and
versions, scheduled transition deadlines, and active assignments with their
completion deadlines. The simulator recreates one goroutine per driver and
resumes each timer using the remaining time. It does not poll on a fixed
interval or reroll a previously persisted duration.

The driver lifecycle is constrained to `RED -> GREEN -> YELLOW -> GREEN` and
`GREEN -> RED`. A driver starts red for 15–60 seconds; an assigned driver is
yellow for 15–40 seconds; an idle green driver starts 1-in-6 rolls after 60
seconds, then rolls every five seconds; a roll of six makes the driver red for
1–2 minutes. A yellow driver never transitions directly to red.

### Keep monitoring and packaging service-owned

Expose Spring Boot health/readiness endpoints and Prometheus metrics with
bounded labels. Add a non-root Java 21 container image and `.dockerignore` in
this repository. The platform repository remains responsible for Compose
networking, MongoDB, RabbitMQ topology, and the Prometheus scrape job.

## Risks / Trade-offs

- **MongoDB multi-document consistency adds local setup complexity** -> Use a
  single-node replica set in Compose and test atomic assignment transactions.
- **At-least-once events and HTTP timeouts can repeat work** -> Use unique
  order/assignment IDs, state versions, and idempotent persistence and
  callbacks.
- **The simulator may be unavailable after a driver is marked yellow** ->
  Persist the assignment and dispatch work before making the HTTP call, retry
  with the same IDs, and reconcile from the snapshot after recovery.
- **No historical backfill means old orders remain outside delivery** ->
  Keep the rollout rule explicit; any future backfill must be a separate,
  controlled operation.
- **Twenty drivers limit simulated delivery capacity regardless of service
  throughput** -> Keep consumer and dispatch concurrency configurable; driver
  capacity remains an intentional simulation constraint.
- **Cross-repository contract changes can drift** -> Keep the event schema and
  fixtures in the platform repository and test compatibility there before
  enabling publishers.

## Migration Plan

1. Define the version-2 order schema and `DeliveryRequested` event in the
   platform repository.
2. Add transactional outbox publication to the Online and In-Store Order
   Services. Publish only for newly accepted delivery-eligible orders.
3. Configure MongoDB as a replica set, the durable RabbitMQ queue/DLQ, Delivery,
   Courier Simulator, and scrape targets in platform Compose.
4. Start Delivery and the simulator before enabling the Order Service
   publishers. Verify new delivery events and driver assignment end to end.
5. Do not backfill pre-existing orders. Rollback by disabling publishers and
   stopping the consumer; unacknowledged or queued messages remain recoverable.

## Open Questions

- Exact HTTP timeout, retry/backoff, and worker-concurrency values can be
  selected during implementation and load testing; they must remain
  configurable and bounded.
