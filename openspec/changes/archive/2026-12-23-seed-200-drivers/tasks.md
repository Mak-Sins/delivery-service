# Tasks

## 1. Expand the seeded driver pool

- [x] 1.1 Update driver seeding to create stable IDs `driver-01` through `driver-200` with 40 drivers per existing city, and extend persistence integration tests to verify the population, city distribution, legacy IDs, and that reseeding preserves existing driver state; verify with `mvn -Dtest=DeliveryPersistenceIntegrationTests test`.

## 2. Verify Delivery Service behavior

- [x] 2.1 Run the full Delivery Service test suite with `mvn test` and confirm all tests pass.
