# Spec Delta

## Purpose

Defines the size, stable identities, city distribution, and restart-safe seeding behavior of the Delivery Service's built-in synthetic driver pool.

## ADDED Requirements

### Requirement: Seed 500 built-in drivers across the existing cities
The service SHALL seed built-in driver IDs `driver-01` through `driver-500`, with 100 drivers assigned to each existing city in the established city order. Existing IDs through `driver-200` SHALL retain their current city assignments; the additional IDs SHALL fill each city with 60 more drivers.

#### Scenario: Seed a fresh database
- **WHEN** the service starts with no built-in driver records
- **THEN** it creates all 500 built-in IDs and assigns exactly 100 to each existing city

#### Scenario: Extend the current pool
- **GIVEN** built-in IDs `driver-01` through `driver-200` already exist
- **WHEN** the service seeds the expanded pool
- **THEN** those IDs retain their existing city assignments and the service adds IDs `driver-201` through `driver-500` with 60 additional drivers per city

### Requirement: Seed the driver pool without resetting persisted state
Pool seeding SHALL be idempotent and SHALL NOT overwrite persisted state, state version, transition timestamps, or active assignments for existing drivers.

#### Scenario: Seed after an existing driver has changed
- **GIVEN** an existing driver has a non-default state, transition timestamp, state version, or active assignment
- **WHEN** the service starts or retries pool seeding
- **THEN** the driver's persisted values remain unchanged
