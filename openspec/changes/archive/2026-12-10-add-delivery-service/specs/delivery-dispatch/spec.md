# Spec Delta

## Purpose

The delivery-dispatch capability durably accepts eligible delivery requests,
assigns same-city available drivers, and coordinates simulated delivery
completion without blocking order submission.

## ADDED Requirements

### Requirement: Accept valid delivery requests
The service MUST consume version 1 `DeliveryRequested` events containing an event ID, order ID, request timestamp, and a valid delivery address with an allowed city, street name, and house number from 1 through 50.

#### Scenario: Valid delivery event arrives
- **WHEN** the service receives a valid supported delivery event
- **THEN** it records the delivery request for assignment

#### Scenario: Invalid delivery address arrives
- **WHEN** the service receives an event with an unsupported city or street, or a house number outside 1 through 50
- **THEN** it does not create a delivery and routes the message to the dead-letter queue with a stable failure reason

### Requirement: Persist delivery requests idempotently
The service MUST persist a delivery request before acknowledging its RabbitMQ message and MUST deduplicate requests by `orderId`.

#### Scenario: Delivery event is persisted
- **WHEN** a valid event is received and its database transaction commits
- **THEN** the service acknowledges the RabbitMQ message

#### Scenario: Equivalent delivery event is redelivered
- **WHEN** the service receives the same `orderId` and equivalent address again
- **THEN** it creates no second delivery and safely acknowledges the duplicate

#### Scenario: Conflicting event reuses an order ID
- **WHEN** the service receives the same `orderId` with a different delivery address
- **THEN** it creates no second delivery and dead-letters the conflicting event

#### Scenario: Database is temporarily unavailable
- **WHEN** the service cannot persist a valid event because of a transient database failure
- **THEN** it does not acknowledge the RabbitMQ message

### Requirement: Assign only an eligible same-city driver
The service MUST assign a delivery only to a `GREEN` driver whose city matches the delivery city, and MUST atomically prevent a driver from being assigned to more than one active delivery.

#### Scenario: Matching green driver is available
- **WHEN** a pending delivery has a same-city `GREEN` driver available
- **THEN** the service assigns that driver and changes the driver's state to `YELLOW`

#### Scenario: No matching green driver is available
- **WHEN** a delivery is received and no same-city `GREEN` driver is available
- **THEN** the service retains it as `PENDING`

#### Scenario: Driver becomes green with pending deliveries
- **WHEN** a driver becomes `GREEN` and pending deliveries exist for that city
- **THEN** the service assigns the oldest pending delivery first

#### Scenario: Concurrent delivery requests compete for one driver
- **WHEN** multiple pending deliveries attempt to claim the same available driver concurrently
- **THEN** no more than one delivery is assigned to that driver

### Requirement: Enforce driver state transitions
The service MUST persist only the allowed driver transitions `RED -> GREEN`, `GREEN -> YELLOW`, `YELLOW -> GREEN`, and `GREEN -> RED`; only `GREEN` drivers are assignable.

#### Scenario: Valid driver transition is reported
- **WHEN** the simulator reports an allowed transition using the current driver state version
- **THEN** the service persists the new state and transition time

#### Scenario: Yellow driver is reported as red
- **WHEN** the simulator reports a `YELLOW -> RED` transition
- **THEN** the service rejects the transition and leaves the active assignment unchanged

#### Scenario: Stale transition is reported
- **WHEN** a transition references an older driver state version
- **THEN** the service does not overwrite the current driver state

### Requirement: Coordinate assignment with the simulator
The service MUST dispatch accepted assignments to the Courier Simulator using bounded HTTP requests and stable assignment IDs, without waiting for the simulated delivery to finish.

#### Scenario: Assignment is accepted by the simulator
- **WHEN** the service dispatches an assignment
- **THEN** the simulator responds promptly with acceptance and the service continues delivery processing independently of the simulated duration

#### Scenario: Assignment request times out
- **WHEN** the service does not receive an HTTP response before its configured timeout
- **THEN** it retains the assignment and retries using the same assignment ID and completion deadline

#### Scenario: Simulator receives a duplicate assignment
- **WHEN** the simulator receives the same assignment ID and equivalent assignment data again
- **THEN** it does not create a second timer or reset the persisted completion deadline

### Requirement: Complete deliveries idempotently
The service MUST complete an active delivery and return its driver to `GREEN` only for a valid completion callback matching that delivery's active assignment.

#### Scenario: Active assignment completes
- **WHEN** the service receives a valid completion callback for an active assignment
- **THEN** it marks the delivery `COMPLETED` and changes its assigned driver from `YELLOW` to `GREEN`

#### Scenario: Completion callback is repeated
- **WHEN** the service receives the same completion callback more than once
- **THEN** the delivery is completed only once and the repeated callback is handled idempotently

#### Scenario: Callback references an unknown assignment
- **WHEN** the service receives a completion callback for an unknown or mismatched assignment
- **THEN** it does not complete a delivery or change a driver state

### Requirement: Recover simulation deadlines after restart
The service MUST retain active assignment and driver-transition deadlines so the simulator can resume remaining time after a restart without rerolling an existing timer.

#### Scenario: Simulator restarts with active assignments
- **WHEN** the simulator requests a state snapshot after restarting
- **THEN** the service returns current driver states, state versions, scheduled transition deadlines, and active assignment completion deadlines

#### Scenario: A persisted deadline has elapsed
- **WHEN** the simulator reconciles a deadline that has already elapsed
- **THEN** the corresponding transition is applied once using its stable transition ID

### Requirement: Do not backfill historical orders
The delivery workflow MUST be triggered by delivery-request events and MUST NOT scan Order Service databases to discover orders that have no event.

#### Scenario: Pre-integration order has no event
- **WHEN** an order predating outbox integration has no `DeliveryRequested` event
- **THEN** the Delivery Service does not create a delivery for it automatically
