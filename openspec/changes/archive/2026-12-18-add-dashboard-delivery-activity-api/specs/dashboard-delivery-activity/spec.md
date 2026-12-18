# Spec Delta

## Purpose

Provides the local operations dashboard with read-only delivery lifecycle summaries, without changing the courier simulator's snapshot contract or delivery behavior.

## ADDED Requirements

### Requirement: Dashboard delivery activity is grouped by lifecycle
Delivery Service MUST expose `GET /internal/v1/dashboard/deliveries` with active delivery summaries and at most 30 recently completed delivery summaries.

#### Scenario: Active deliveries are returned
- **WHEN** the dashboard requests delivery activity
- **THEN** `activeDeliveries` contains every `PENDING` and `ASSIGNED` delivery, ordered by `requestedAt` ascending and then `orderId` ascending, with `orderId`, `city`, `status`, `requestedAt`, `assignedAt`, and `assignedDriverId`

#### Scenario: Recent completed deliveries are returned
- **WHEN** the dashboard requests delivery activity
- **THEN** `recentCompletedDeliveries` contains at most the 30 most recently completed deliveries, ordered by `completedAt` descending and then `orderId` ascending, with the active summary fields and `completedAt`

#### Scenario: No deliveries match a lifecycle group
- **WHEN** there are no active deliveries or no completed deliveries
- **THEN** the corresponding response property is an empty array

### Requirement: Dashboard delivery activity remains read-only and isolated
The dashboard activity endpoint MUST read persisted Delivery Service state without changing it and MUST NOT change the existing courier simulator snapshot contract.

#### Scenario: Dashboard requests delivery activity
- **WHEN** a client requests the dashboard activity endpoint
- **THEN** the request does not assign, complete, or otherwise mutate deliveries or drivers

#### Scenario: Courier simulator requests its snapshot
- **WHEN** the courier simulator requests `GET /internal/v1/courier/snapshot`
- **THEN** it continues to receive the existing courier snapshot response shape
