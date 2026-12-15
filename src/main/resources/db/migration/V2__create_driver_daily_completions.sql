CREATE TABLE driver_daily_completions (
    driver_id TEXT NOT NULL REFERENCES drivers(driver_id),
    completion_date DATE NOT NULL,
    completed_count BIGINT NOT NULL CHECK (completed_count > 0),
    PRIMARY KEY (driver_id, completion_date)
);

CREATE INDEX driver_daily_completions_date_driver_idx
    ON driver_daily_completions(completion_date, driver_id);

INSERT INTO driver_daily_completions (driver_id, completion_date, completed_count)
SELECT assigned_driver_id,
       (completed_at AT TIME ZONE 'Europe/Belgrade')::date,
       COUNT(*)
FROM deliveries
WHERE status = 'COMPLETED'
  AND completed_at IS NOT NULL
  AND (completed_at AT TIME ZONE 'Europe/Belgrade')::date =
      (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Belgrade')::date
GROUP BY assigned_driver_id, (completed_at AT TIME ZONE 'Europe/Belgrade')::date;
