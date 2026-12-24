# Tasks

## 1. Expand the seeded driver pool

- [x] 1.1 Extend seeding to IDs `driver-01` through `driver-500`, keeping IDs 1–200 mapped as today and adding 60 drivers per city; verify the final mapping in a fresh database.
- [x] 1.2 Extend persistence integration tests to verify 500 built-in drivers, 100 per city, preserved existing city assignments, and unchanged state/active assignments after reseeding; run the targeted delivery persistence tests.
- [x] 1.3 Update Delivery Service documentation that states the pool size and verify its documented city distribution matches the seeder and tests.
