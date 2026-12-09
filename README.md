# Delivery Service

The Delivery Service is a Java 21 / Spring Boot application. It consumes
`DeliveryRequested` events from RabbitMQ, stores delivery and driver state in
MongoDB, and dispatches assignments to the Courier Simulator. The service
repository does not include Docker Compose; MongoDB, RabbitMQ, and the
simulator are external dependencies.

## Prerequisites

- JDK 21 and Maven 3.9 or later for running from source.
- MongoDB configured as a replica set, required for multi-document
  transactions. The default local URI is
  `mongodb://localhost:27017/delivery?replicaSet=rs0`.
- RabbitMQ reachable at `localhost:5672` with credentials from the
  [configuration reference](./SPEC.md#environment-configuration).
  The application declares its durable delivery-request and dead-letter
  exchanges, queues, and bindings when it connects.
- A Courier Simulator reachable at `http://localhost:8090` for assignment
  dispatch. Set `DELIVERY_DISPATCH_ENABLED=false` when running without the
  simulator.

The MongoDB replica set must advertise a hostname reachable from the
application. For Docker Compose, use the MongoDB service DNS name both in the
replica-set configuration and in `MONGODB_URI`.

See [SPEC.md](./SPEC.md) for all configuration variables, RabbitMQ topology,
event contract, simulator API, and response semantics.

## Run locally

Start MongoDB as a replica set and RabbitMQ before starting the application.
Then, from this directory, run:

```powershell
mvn spring-boot:run
```

The defaults expect MongoDB on port 27017, RabbitMQ on port 5672, and the
simulator on port 8090. Override those defaults through environment variables;
for example:

```powershell
$env:MONGODB_URI = "mongodb://localhost:27017/delivery?replicaSet=rs0"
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

## Run tests

```powershell
mvn test
```

Integration tests use Testcontainers for MongoDB and RabbitMQ. Delivery event
compatibility tests also require the canonical contract fixtures from the
sibling `food-ordering-platform` checkout at `..\food-ordering-platform\contracts`.
If the contracts directory is elsewhere, pass
`-Dplatform.contracts.dir=<contracts-directory>` to Maven.

## Build and run the container

Build the multi-stage Java 21 image:

```powershell
docker build -t delivery-service:local .
```

Start the image after its dependencies are running. From inside Docker,
`host.docker.internal` can be used to reach services on the host:

```powershell
docker run --rm --name delivery-service -p 8080:8080 `
  -e MONGODB_URI="mongodb://host.docker.internal:27017/delivery?replicaSet=rs0" `
  -e RABBITMQ_HOST="host.docker.internal" `
  -e RABBITMQ_USERNAME="guest" `
  -e RABBITMQ_PASSWORD="guest" `
  -e SIMULATOR_BASE_URL="http://host.docker.internal:8090" `
  delivery-service:local
```

For this example, the MongoDB replica set must advertise
`host.docker.internal`; if it advertises another reachable host, use that host
in `MONGODB_URI`.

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

The platform's Docker Compose configuration must provide MongoDB as a
single-node replica set, RabbitMQ with credentials/topology compatible with
this service, this service, the Courier Simulator, and Prometheus scraping.
The Order Services, platform Compose files, and historical-order backfill are
outside this repository's scope. Start Delivery and the simulator before
enabling the Order Service publishers; see the migration sequence in
[SPEC.md](./SPEC.md).
