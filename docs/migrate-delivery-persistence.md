# Delivery MongoDB-to-PostgreSQL Migration

This is an offline, one-shot migration of Delivery-owned records from the four
MongoDB collections (`drivers`, `deliveries`, `simulator_dispatch`, and
`driver_transitions`) into the PostgreSQL schema managed by Flyway. The command
does not modify or delete MongoDB data, switch application traffic, or clean up
volumes.

## Maintenance-window requirements

1. Use the platform Compose migration profile and its dedicated one-shot
   Delivery migration service. The service must have access to the existing
   MongoDB replica set and the dedicated Delivery PostgreSQL database. The
   platform repository owns its Compose service name, credentials, volume
   provisioning, and exact Compose invocation.
2. Stop every Delivery and Courier Simulator instance before taking the source
   backup or running the migration. Keep RabbitMQ running so durable delivery
   requests remain queued; do not purge or manually acknowledge them.
3. Ensure no other process writes to the four MongoDB collections or the
   PostgreSQL Delivery tables during migration. Do not start the normal
   Delivery service against PostgreSQL before the migration succeeds.
4. Preserve the existing MongoDB volume and a verified backup through cutover.
   Never use `docker compose down --volumes` during this procedure.

The platform migration profile is planned in the sibling
`configure-delivery-postgres` change. Its one-shot service should run this
image's normal entry point with these arguments and both database connections:

```text
--spring.profiles.active=migration
--delivery.migration.execute=true
```

For the platform Compose service, pass those as arguments to the image's
existing entry point:

```yaml
command:
  - --spring.profiles.active=migration
  - --delivery.migration.execute=true
```

In the service image, the equivalent command is:

```text
java -jar /app/app.jar --spring.profiles.active=migration --delivery.migration.execute=true
```

Do not substitute the regular long-running Delivery or Courier services for
the one-shot migration service. The `migration` Spring profile disables the
web server, RabbitMQ listeners/admin declarations, simulator dispatch, and
driver seeding. The explicit `delivery.migration.execute=true` flag is
required; without it, no import is run.

## Back up the MongoDB volume

Stop Delivery and Courier first. Stop MongoDB before taking a filesystem-level
volume backup so the files are consistent. In PowerShell, from the platform
repository, resolve the existing Compose volume and archive it to the current
directory:

```powershell
docker compose --profile migration stop delivery-service courier-simulator
docker compose --profile migration stop mongodb

$mongoVolumes = @(docker volume ls `
  --filter "label=com.docker.compose.project=food-ordering-platform" `
  --filter "label=com.docker.compose.volume=mongodb_data" `
  --format "{{.Name}}")
if ($LASTEXITCODE -ne 0 -or $mongoVolumes.Count -ne 1) {
  throw "Expected exactly one existing food-ordering-platform MongoDB volume."
}

$backupName = "delivery-mongodb-" + (Get-Date -Format "yyyyMMdd-HHmmss") + ".tar.gz"
docker run --rm `
  --mount "type=volume,src=$($mongoVolumes[0]),dst=/source,readonly" `
  --mount "type=bind,source=$((Get-Location).Path),target=/backup" `
  alpine:3.21 sh -c "tar -czf '/backup/$backupName' -C /source . && tar -tzf '/backup/$backupName' > /dev/null"
if ($LASTEXITCODE -ne 0) {
  throw "MongoDB volume backup or archive verification failed."
}
Get-Item (Join-Path (Get-Location) $backupName) | Select-Object Name, Length
```

Keep the archive outside the Compose-managed volumes. Restart MongoDB and wait
for the replica-set initializer to complete before running the migration:

```powershell
docker compose --profile migration up -d --wait mongodb mongodb-init postgres
```

## Run and verify the migration

Provision the dedicated Delivery database and credentials using the platform
repository's documented PostgreSQL provisioning procedure. The migration
profile must supply:

- `MONGODB_URI` for the existing replica-set database;
- `SPRING_DATASOURCE_URL`;
- `SPRING_DATASOURCE_USERNAME`; and
- `SPRING_DATASOURCE_PASSWORD`.

Flyway applies the target schema when the migration application starts. Run
the platform's one-shot service with its `migration` Compose profile and the
arguments shown above. The Compose service must not start the normal Delivery
or Courier containers.

For a host-run migration instead, build the executable JAR and provide
reachable source and target connection strings through those environment
variables, then run:

```powershell
mvn -B -DskipTests package
java -jar target/delivery-service-0.0.1-SNAPSHOT.jar `
  --spring.profiles.active=migration `
  --delivery.migration.execute=true
```

The command imports all four collections in one PostgreSQL transaction,
preserving each identifier and persisted field. It accepts a target row only
when every persisted value matches the source; it never overwrites a differing
row. PostgreSQL constraints reject invalid references or duplicate unique
keys. After importing, it compares all persisted values and requires the row
count of each target table to equal its MongoDB source collection. A conflict,
constraint error, or count/state mismatch fails the command and rolls back the
entire PostgreSQL transaction.

On success, confirm the process exits with code 0 and review its
`MongoDB migration verified` log entry for counts of all four collections.
Optionally query `drivers`, `deliveries`, `simulator_dispatch`, and
`driver_transitions` in the dedicated target database and compare their counts
with that summary. Do not proceed if the process fails, the counts differ, or
the application logs report a conflict.

An exact rerun is safe: identical rows are left unchanged and verified.
Interrupted PostgreSQL transactions roll back; a rerun then imports them
again. Rows that differ, extra target rows, or target state written by another
process are not reconciled automatically and must be investigated.

## Cutover and recovery

1. After successful verification, start Delivery against PostgreSQL and check
   `http://localhost:8083/actuator/health/readiness` (use the platform's
   configured host port). Confirm it reports healthy before starting or
   unpausing Courier.
2. Resume the standard Compose stack. MongoDB must not be required by the
   standard stack; retain its source volume and backup as recovery material.
   RabbitMQ delivery requests accumulated during the maintenance window can
   then be consumed normally.
3. Before PostgreSQL has accepted new application writes, a failed cutover can
   return to the previous MongoDB-backed application version using the
   preserved source. The new PostgreSQL-backed image does not use MongoDB as
   its runtime database.
4. After PostgreSQL has accepted new writes, do not switch back to the stale
   MongoDB source. Preserve PostgreSQL, reconcile any changes, and prefer a
   forward fix. Keep the backup until the operator explicitly accepts the
   cutover; deleting MongoDB data is a separate, deliberate operation.

The exact Compose service name and database variable names are owned by the
platform migration profile. Use that repository's README for its current
invocation; this runbook defines the command arguments and operational
constraints the profile must honor.
