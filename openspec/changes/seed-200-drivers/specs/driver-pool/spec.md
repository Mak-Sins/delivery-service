# Spec Delta

## Purpose

Defines the Delivery Service's built-in synthetic driver pool so assignment load tests can use a larger, predictable population without losing existing driver identities or state.

## ADDED Requirements

### Requirement: Seed a 200-driver pool distributed across the existing cities
The service SHALL seed 200 built-in synthetic drivers with stable IDs from `driver-01` through `driver-200`, assigning 40 drivers to each existing city in this order: Beograd, Novi Sad, Niš, Kragujevac, and Subotica. The original 20 IDs SHALL retain their existing city assignments, and the 180 additional IDs SHALL be assigned in 36-driver groups in the same city order.

#### Scenario: Seed the full pool in a fresh database
- **WHEN** the service starts with no built-in driver records
- **THEN** it creates 200 drivers, with exactly 40 in each of the five cities and IDs distributed in the specified city order

#### Scenario: Retain the existing driver identities and city assignments
- **WHEN** the expanded pool is seeded
- **THEN** the existing IDs `driver-01` through `driver-20` remain unchanged and retain their existing city assignments, while the additional IDs fill each city's population to 40

### Requirement: Seed drivers without resetting persisted state
The service SHALL make pool seeding idempotent: starting or retrying seeding MUST NOT overwrite the persisted state, state version, transition timestamps, or active assignment of an existing driver.

#### Scenario: Restart after a driver has changed state
- **GIVEN** a seeded driver has a persisted state, state version, transition timestamps, or active assignment
- **WHEN** the service starts or retries pool seeding
- **THEN** that driver's persisted values remain unchanged
