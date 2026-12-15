# Tasks

## 1. PostgreSQL Schema and Configuration

- [x] 1.1 Add PostgreSQL, JDBC, and Flyway configuration and make readiness depend on the Delivery database; verify startup and unavailable-database behavior with focused tests.
- [x] 1.2 Create Flyway migrations for deliveries, drivers, simulator-dispatch work, and driver-transition records, including required keys and indexes; verify schema creation and constraint behavior against PostgreSQL.

## 2. Relational Persistence and Transactions

- [x] 2.1 Replace Mongo persistence for delivery intake, assignment, completion, and simulator-dispatch retries with JDBC transactions; verify duplicate-event, concurrent-assignment, retry-lease, and atomic-failure cases.
- [x] 2.2 Port driver transitions, transition scheduling, seeding, and persistence-backed metrics to PostgreSQL; verify idempotent transition replay, version conflicts, and that startup seeding does not overwrite existing driver state.

## 3. Offline Data Migration

- [ ] 3.1 Add a one-shot migration command for all four MongoDB collections that preserves identifiers and persisted values, detects conflicting target rows, and verifies counts and key state; verify with representative migration fixtures and safe retry tests.
- [ ] 3.2 Document the Delivery migration command, backup, verification, cutover, and rollback constraints; verify the documented steps align with the platform migration profile.

## 4. Integration and Recovery Verification

- [ ] 4.1 Add PostgreSQL integration coverage for delivery intake, transactional assignment/completion, dispatch retries, driver transitions, and restart recovery; run the focused Maven integration suite.
