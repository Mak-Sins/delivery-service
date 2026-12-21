# Delivery Service

The Delivery Service is a Java 21 / Spring Boot application. It consumes
`DeliveryRequested` events from RabbitMQ, stores delivery and driver state in
PostgreSQL, and dispatches assignments to the Courier Simulator. MongoDB is
used only as the source for the one-shot migration described in
[docs/migrate-delivery-persistence.md](./docs/migrate-delivery-persistence.md).
This repository does not include Docker Compose; PostgreSQL, RabbitMQ, and the
simulator are external dependencies.

## Prerequisites

- JDK 21 and Maven 3.9 or later for running from source.
- PostgreSQL reachable with a dedicated database and credentials for Delivery.
  Flyway applies the Delivery schema on startup.
- RabbitMQ reachable at `localhost:5672` with credentials from the
  [configuration reference](./SPEC.md#environment-configuration). The
  application declares its durable delivery-request and dead-letter exchanges,
  queues, and bindings when it connects.
- A Courier Simulator reachable at `http://localhost:8090` for assignment
  dispatch. Set `DELIVERY_DISPATCH_ENABLED=false` when running without the
  simulator.

The normal runtime requires PostgreSQL, not MongoDB. `MONGODB_URI` is read only
when the `migration` profile is active. See [SPEC.md](./SPEC.md) for all
configuration variables, RabbitMQ topology, event contract, simulator API, and
response semantics.

## Run locally

Start PostgreSQL, RabbitMQ, and (unless dispatch is disabled) the simulator.
Then set the database connection and RabbitMQ credentials and start the
application:

```powershell
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:5432/delivery"
$env:SPRING_DATASOURCE_USERNAME = "delivery"
$env:SPRING_DATASOURCE_PASSWORD = "replace-with-a-local-secret"
$env:RABBITMQ_HOST = "localhost"
$env:RABBITMQ_USERNAME = "guest"
$env:RABBITMQ_PASSWORD = "guest"
$env:SIMULATOR_BASE_URL = "http://localhost:8090"
mvn spring-boot:run
```

Check liveness and readiness:

```powershell
Invoke-WebRequest http://localhost:8080/actuator/health/liveness
Invoke-WebRequest http://localhost:8080/actuator/health/readiness
```

Prometheus scrapes `http://localhost:8080/actuator/prometheus`. The exposed
application metrics use only bounded outcome/state labels, never order,
driver, or assignment identifiers.

The assignment performance timers are:

| Prometheus metric | Unit | Labels | Meaning |
| --- | --- | --- | --- |
| `driver_selection_duration_seconds` | seconds | `outcome`: `selected`, `no_available_driver`, `error` | Available-driver lookup duration, including database lock wait |
| `delivery_assignment_duration_seconds` | seconds | `outcome`: `assigned`, `no_pending_delivery`, `no_available_driver`, `error` | Full assignment call duration, including transaction retries |
| `db_query_duration_seconds` | seconds | `operation`: fixed assignment operation; `outcome`: `success`, `error` | Duration of the selected assignment-path database operation |
| `deliveries_completed_total` | count | none | Deliveries that reached their first completed transition |
| `delivery_duration_seconds` | seconds | none | Physical delivery duration from persisted assignment to completion |
| `delivery_waiting_time_seconds` | seconds | none | Assignment waiting time from persisted request to assignment |

The timer metrics expose Prometheus `_bucket`, `_count`, and `_sum` series.
The fixed `operation` values are `find_pending_delivery`,
`find_available_driver`, `assign_driver`, `assign_delivery`, and
`insert_dispatch`. No order, driver, assignment, city, or SQL text is used as
a label. The standard Hikari `hikaricp_connections_pending` gauge reports
pending database connection requests.

`deliveries_completed_total` increments only for the first `COMPLETED` outcome;
accepted or conflicting completion replay does not increment it.
`delivery_duration_seconds` is assignment-to-completion time, not
Router-to-order-service latency. `delivery_waiting_time_seconds` is
request-to-assignment waiting, not the full assignment-call latency.

Inspect the endpoint from PowerShell:

```powershell
curl.exe --fail http://localhost:8080/actuator/prometheus
```

## Local dashboard delivery activity

The local operations dashboard can read persisted delivery activity from
`GET http://localhost:8080/internal/v1/dashboard/deliveries`. The response has
`activeDeliveries` (all pending and assigned deliveries) and
`recentCompletedDeliveries` (up to 30 newest completions). Active entries
contain `orderId`, `city`, `status`, `requestedAt`, `assignedAt`, and
`assignedDriverId`; `assignedAt` and `assignedDriverId` are null while pending.
Completed entries contain those same fields plus `completedAt`. Empty groups
are returned as empty arrays. Delivery street and house-number details are
not exposed.

This internal endpoint has no separate authentication and is intended only
for local development. Do not expose it through a public ingress. When
publishing the service port from Docker, bind it to host loopback, for example
`127.0.0.1:8080:8080`, rather than all host interfaces. From the local machine,
query it with:

```powershell
Invoke-RestMethod http://localhost:8080/internal/v1/dashboard/deliveries
```

## Run tests

```powershell
mvn test
```

Integration tests use Testcontainers for PostgreSQL, MongoDB, and RabbitMQ.
Delivery event compatibility tests also require the canonical contract
fixtures from the sibling `food-ordering-platform` checkout at
`..\food-ordering-platform\contracts`. If the contracts directory is
elsewhere, pass `-Dplatform.contracts.dir=<contracts-directory>` to Maven.

## Build and run the container

Build the multi-stage Java 21 image:

```powershell
docker build -t delivery-service:local .
```

Start the image after its dependencies are running. From inside Docker,
`host.docker.internal` can be used to reach services on the host:

```powershell
docker run --rm --name delivery-service -p 127.0.0.1:8080:8080 `
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://host.docker.internal:5432/delivery" `
  -e SPRING_DATASOURCE_USERNAME="delivery" `
  -e SPRING_DATASOURCE_PASSWORD="replace-with-a-local-secret" `
  -e RABBITMQ_HOST="host.docker.internal" `
  -e RABBITMQ_USERNAME="guest" `
  -e RABBITMQ_PASSWORD="guest" `
  -e SIMULATOR_BASE_URL="http://host.docker.internal:8090" `
  delivery-service:local
```

Supply credentials through a local secret manager or ignored environment file
in real deployments; do not commit them.

The container runs as UID 10001 and includes a readiness health check. Verify
readiness directly and check the container health status. Docker may report
`starting` until its next health-check interval:

```powershell
docker inspect --format='{{.State.Health.Status}}' delivery-service
Invoke-WebRequest http://localhost:8080/actuator/health/readiness
```

## Platform integration prerequisites

Before enabling delivery publication, the platform contract must provide
version 2 order fulfillment fields and the canonical version 1
`DeliveryRequested` schema/fixtures. Both Online and In-Store Order Services
must publish delivery events from transactional outboxes in the same
transaction as newly accepted eligible orders. In-store pickup orders must
not publish delivery events.

The platform's standard Docker Compose configuration must provide PostgreSQL
with a dedicated Delivery database, RabbitMQ with credentials/topology
compatible with this service, the Courier Simulator, and Prometheus scraping.
MongoDB is retained only in the platform's opt-in `migration` profile for the
cutover; the platform repository owns the Compose wiring and database
provisioning. See [the migration runbook](./docs/migrate-delivery-persistence.md)
before cutover. The Order Services, platform Compose files, and historical-order
backfill are outside this repository's scope.
