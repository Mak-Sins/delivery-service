# Proposal

## Why

Orders that require delivery currently have no delivery workflow or driver
assignment capability. This change introduces a durable Delivery Service that
can accept eligible orders, assign available same-city drivers, and coordinate
their simulated delivery lifecycle independently of order submission.

## What Changes

- Add a Java 21 / Spring Boot Delivery Service that consumes versioned,
  minimal `DeliveryRequested` events from RabbitMQ.
- Persist delivery requests and authoritative driver state in a private
  MongoDB database; make event handling and driver assignment safe under
  at-least-once delivery and concurrent requests.
- Seed 20 synthetic drivers across five Serbian cities and assign only
  matching-city `GREEN` drivers; retain requests as pending when none are
  available.
- Coordinate assignment, completion, and driver state transitions with the
  separate Go Courier Simulator over bounded, idempotent HTTP requests.
- Add service health and Prometheus metrics, a Dockerfile, and container
  configuration requirements.
- Do not automatically backfill orders that predate delivery-event
  publication.

## Capabilities

### New Capabilities

- `delivery-dispatch`: Consume durable delivery requests, maintain driver and
  delivery state, assign eligible drivers, and coordinate simulated
  completion.

### Modified Capabilities

None.

## Impact

- New runtime application, HTTP integration contract, MongoDB persistence,
  and RabbitMQ consumer in this repository.
- Requires a version-2 order contract and a canonical `DeliveryRequested`
  event schema in the platform repository, plus transactional outbox
  publishers in the Online and In-Store Order Services. Those repository
  changes are prerequisites, not implementation work in this change.
- Requires the Courier Simulator's versioned internal HTTP API.
- Requires later platform-repository updates for Docker Compose, MongoDB,
  RabbitMQ topology, and Prometheus scraping.
- Pickup simulation and `isPickedUp` / `pickedUpAt` lifecycle updates remain
  outside this service's scope.
