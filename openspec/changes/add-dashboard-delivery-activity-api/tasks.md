# Tasks

## 1. Delivery activity read model

- [x] 1.1 Add read-only queries and summary mapping for all `PENDING`/`ASSIGNED` deliveries and the newest 30 `COMPLETED` deliveries; verify status filtering, field projection, ordering, and the completion limit with repository integration tests.
- [ ] 1.2 Expose `GET /internal/v1/dashboard/deliveries` with stable empty arrays and the specified response fields; verify response serialization and that the existing courier snapshot endpoint retains its current shape.
- [ ] 1.3 Document the local dashboard endpoint and its loopback-only use in the Delivery Service documentation; verify the documented route and response fields match the implementation.
