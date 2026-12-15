# Spec Delta

## Purpose

Dispatches deliveries to eligible couriers using a simulated city map and persists the customer-facing delivery lifecycle and recoverable trip progress.

## ADDED Requirements

### Requirement: Delivery Service accepts location-bearing request events
Delivery Service MUST create deliveries from valid `DeliveryRequested` version 2 events and MUST treat repeated equivalent events as idempotent by event and order identity.

#### Scenario: Valid version 2 event creates a pending delivery
- **WHEN** a valid version 2 event contains a supported address and simulated location
- **THEN** one delivery is persisted with customer status PENDING and dispatch begins

#### Scenario: Equivalent event is delivered more than once
- **WHEN** Delivery Service receives the same event again with equivalent order, address, and location values
- **THEN** it creates no duplicate delivery or offer

#### Scenario: Version 1 event arrives after cutover
- **WHEN** Delivery Service receives a version 1 event after the V1 drain and cutover
- **THEN** it rejects the event as unsupported without creating a delivery

### Requirement: Dispatch selects the nearest eligible driver
For each pending delivery, Delivery Service MUST offer it to an available GREEN driver in the same city whose simulated location is valid, ordered by shortest ring distance to restaurant location 3.

#### Scenario: Nearest eligible driver is selected
- **WHEN** multiple available GREEN drivers are in the delivery city
- **THEN** Delivery Service selects the driver with the shortest circular distance to location 3

#### Scenario: Equal-distance drivers have deterministic order
- **WHEN** eligible drivers have equal distance to the restaurant
- **THEN** Delivery Service selects the driver with the lexicographically smallest driver ID first

#### Scenario: Busy or locationless drivers are skipped
- **WHEN** a same-city driver is RED, has no valid location, has an open offer, or has an active delivery
- **THEN** Delivery Service does not offer that driver the pending delivery

#### Scenario: No eligible driver is available
- **WHEN** a pending delivery has no eligible GREEN driver in its city
- **THEN** it remains PENDING and is retried when driver capacity becomes available

### Requirement: Delivery offers are bounded and retryable
Delivery Service MUST keep at most one open offer per driver and one current offer per delivery, and MUST persist each offer's stable ID, expiry, and offered payout before dispatching it.

#### Scenario: Offer is created with the base payout and deadline
- **WHEN** an eligible driver is selected for a delivery with no prior declines
- **THEN** the service creates a unique offer ID, offers 200 RSD, and sets a five-second expiry

#### Scenario: Decline or timeout advances the offer loop
- **WHEN** the current offer is declined or expires without a response
- **THEN** Delivery Service records one decline and immediately offers the delivery to the next eligible driver

#### Scenario: Payout increases after every two declines
- **WHEN** a delivery reaches its second, fourth, or subsequent even-numbered decline
- **THEN** the next offer payout increases by 30 percent from the previous tier with no maximum

#### Scenario: All eligible drivers decline
- **WHEN** every eligible driver in the city declines or times out for the current loop
- **THEN** Delivery Service immediately starts another loop at the payout tier earned by the decline count

#### Scenario: Driver capacity becomes available
- **WHEN** a driver declines, an offer expires, or an active delivery releases its driver
- **THEN** Delivery Service retries pending deliveries for that city

### Requirement: Accepted offers start a persisted delivery journey
When a driver accepts an offer, Delivery Service MUST reserve that driver, move the driver to YELLOW, and persist the delivery's customer status as PREPARING before scheduling trip progress.

#### Scenario: Offer acceptance starts preparation
- **WHEN** an open offer is accepted before its expiry
- **THEN** the delivery becomes PREPARING, the driver becomes YELLOW, and the accepted offer cannot be reassigned

#### Scenario: Duplicate acceptance callback is idempotent
- **WHEN** the same accepted offer response is delivered more than once
- **THEN** Delivery Service returns the prior outcome and does not create another assignment

#### Scenario: Declined offer record is cleared
- **WHEN** a decline or expiry is durably recorded
- **THEN** the transient offer is cleared while the delivery's decline count and payout tier remain persisted

#### Scenario: Accepted offer record is cleared
- **WHEN** an offer acceptance and driver reservation are durably recorded
- **THEN** the transient offer is cleared while its accepted offer ID remains on the active delivery for idempotent callbacks

### Requirement: Customer-facing delivery status follows the simulated trip
Each delivery MUST persist exactly one current customer-facing status from PENDING, PREPARING, OUT_FOR_DELIVERY, NEAR_DESTINATION, or DELIVERED, independently of internal offer and trip phases.

#### Scenario: Courier arrives at the restaurant
- **WHEN** the accepted courier completes travel to restaurant location 3 and the five-second pickup pause
- **THEN** the delivery status becomes OUT_FOR_DELIVERY

#### Scenario: Courier reaches one location from the destination
- **WHEN** the courier reaches a ring location one edge from the delivery destination
- **THEN** the delivery status becomes NEAR_DESTINATION

#### Scenario: Courier arrives at the destination
- **WHEN** the courier reaches the delivery destination
- **THEN** the delivery status becomes DELIVERED while the driver remains YELLOW for the five-second drop-off pause

#### Scenario: Drop-off pause releases the driver
- **WHEN** the five-second pause after delivery completion ends
- **THEN** the driver becomes GREEN at the destination and pending deliveries are retried

### Requirement: Offers and trip progress recover safely after restart
Delivery Service MUST persist offer and trip deadlines and apply callbacks idempotently so a restart resumes from authoritative delivery and driver state. Each logical offer response and trip-progress callback MUST carry a stable operation ID and expected state version. The simulator MUST retry only transport errors, timeouts, and HTTP 5xx responses, using its configured bounded exponential backoff; each retry MUST reuse the same operation ID and identical request payload, including event timestamps and deadlines. Delivery Service MUST persist the callback's idempotency record atomically with its state change, acknowledge an exact replay idempotently without reapplying the change, reject reuse of an operation ID with different content as a conflict, and reject a stale expected state version without changing current state.

#### Scenario: Callback retry preserves identity and payload
- **WHEN** a simulator callback times out or receives an HTTP 5xx response and is retried
- **THEN** the simulator retries within its configured bounded backoff policy using the same operation ID and identical request payload, and Delivery Service applies the transition at most once even if the original attempt committed

#### Scenario: Operation ID is reused with different content
- **WHEN** Delivery Service receives a callback with an existing operation ID but different content
- **THEN** it returns a conflict and leaves the current delivery and driver state unchanged

#### Scenario: Permanent callback error is not retried
- **WHEN** the simulator receives an HTTP 4xx response for a callback
- **THEN** it does not automatically retry that callback

#### Scenario: Service restarts with an open offer
- **WHEN** Delivery Service restarts while an offer is still open
- **THEN** it restores the same offer ID and expiry instead of creating a second offer

#### Scenario: Service restarts during a trip stage
- **WHEN** Delivery Service restarts while a courier is preparing, traveling, picking up, or dropping off
- **THEN** it restores the persisted stage and deadline without repeating a completed status transition

#### Scenario: Stale simulator callback arrives
- **WHEN** a callback references an expired offer or an expected state version older than the authoritative trip state
- **THEN** Delivery Service rejects or reconciles it without changing the current authoritative delivery state
