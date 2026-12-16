# Spec Delta

## Purpose

Assigns pending deliveries to eligible drivers by balancing successful daily deliveries while preserving city eligibility and safe assignment behavior.

## ADDED Requirements

### Requirement: Only available drivers in the delivery city are eligible
Delivery Service MUST consider only drivers whose city matches the pending delivery's city, whose state is GREEN, and who have no active assignment.

#### Scenario: Available driver from another city is excluded
- **WHEN** an available GREEN driver has no active assignment but their city differs from the pending delivery's city
- **THEN** Delivery Service does not consider that driver for the assignment

#### Scenario: Busy or inactive drivers are excluded
- **WHEN** a driver is YELLOW, RED, or has an active assignment
- **THEN** Delivery Service does not consider that driver for the assignment

### Requirement: Lowest daily completion count determines driver selection
Among eligible drivers, Delivery Service MUST select the driver with the fewest deliveries successfully completed on the current Europe/Belgrade calendar date, based on each delivery's `completedAt` timestamp.

#### Scenario: Driver with fewer completions is preferred
- **WHEN** eligible drivers have different completion counts for the current business date
- **THEN** Delivery Service selects a driver with the lowest count regardless of how long the other drivers have been available

#### Scenario: Previous business date completions do not affect today's ranking
- **WHEN** a driver's completed deliveries have `completedAt` timestamps on a previous Europe/Belgrade calendar date
- **THEN** those deliveries do not increase that driver's count for the current date

### Requirement: Each successful delivery contributes once to daily workload
A successfully completed delivery MUST contribute exactly once to its assigned driver's count for the Europe/Belgrade calendar date derived from `completedAt`. Counts MUST include qualifying completed deliveries already persisted before this capability is enabled.

#### Scenario: First successful completion is counted
- **WHEN** an assigned delivery is durably marked COMPLETED
- **THEN** its assigned driver receives one completion in the date derived from `completedAt`

#### Scenario: Duplicate completion callback does not change the count
- **WHEN** Delivery Service receives an equivalent replay of a completion that was already applied
- **THEN** the driver's daily completion count is not incremented again

#### Scenario: Existing same-day completions are included
- **WHEN** the selection algorithm is enabled with deliveries already completed on the current business date
- **THEN** those deliveries contribute to their assigned drivers' counts

### Requirement: Equal daily counts are broken by availability duration
When eligible drivers have equal daily completion counts, Delivery Service MUST prefer the driver who has been GREEN longest; if availability start times are equal, it MUST choose the lexicographically smallest driver ID.

#### Scenario: Longest-available driver wins a workload tie
- **WHEN** eligible drivers have equal daily completion counts but different times at which they became GREEN
- **THEN** Delivery Service selects the driver who became GREEN first

#### Scenario: Driver ID resolves an exact tie
- **WHEN** eligible drivers have equal daily completion counts and equal availability start times
- **THEN** Delivery Service selects the driver with the lexicographically smallest driver ID

### Requirement: Assignment remains atomic and single-driver
Delivery Service MUST assign at most one active delivery to a driver and atomically persist the selected driver's reservation, the delivery assignment, and simulator-dispatch work.

#### Scenario: Concurrent assignments do not reserve one driver twice
- **WHEN** multiple pending deliveries are assigned concurrently while only one eligible driver is available
- **THEN** at most one delivery is assigned to that driver and the other delivery remains PENDING

#### Scenario: No eligible driver is available
- **WHEN** a pending delivery has no eligible driver in its city
- **THEN** it remains PENDING without changing any driver's state
