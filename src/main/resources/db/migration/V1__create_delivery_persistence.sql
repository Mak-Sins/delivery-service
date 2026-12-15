CREATE TABLE drivers (
    driver_id TEXT PRIMARY KEY,
    city TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('RED', 'GREEN', 'YELLOW')),
    state_version BIGINT NOT NULL CHECK (state_version >= 0),
    state_changed_at TIMESTAMPTZ NOT NULL,
    next_transition_at TIMESTAMPTZ,
    active_assignment_id TEXT,
    CONSTRAINT driver_active_assignment_state_check CHECK (
        (state = 'YELLOW' AND active_assignment_id IS NOT NULL)
        OR (state IN ('RED', 'GREEN') AND active_assignment_id IS NULL)
    )
);

CREATE INDEX driver_city_state_idx
    ON drivers(city, state);

CREATE UNIQUE INDEX driver_active_assignment_unique
    ON drivers(active_assignment_id)
    WHERE active_assignment_id IS NOT NULL;

CREATE TABLE deliveries (
    delivery_id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL,
    event_id TEXT NOT NULL,
    assignment_id TEXT,
    delivery_city TEXT NOT NULL,
    delivery_street_name TEXT NOT NULL,
    delivery_house_number INTEGER NOT NULL CHECK (delivery_house_number BETWEEN 1 AND 50),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'ASSIGNED', 'COMPLETED')),
    requested_at TIMESTAMPTZ NOT NULL,
    assigned_at TIMESTAMPTZ,
    assigned_driver_id TEXT REFERENCES drivers(driver_id),
    completion_due_at TIMESTAMPTZ,
    completion_event_id TEXT,
    completed_at TIMESTAMPTZ,
    CONSTRAINT delivery_order_id_unique UNIQUE (order_id),
    CONSTRAINT delivery_event_id_unique UNIQUE (event_id),
    CONSTRAINT delivery_assignment_id_unique UNIQUE (assignment_id),
    CONSTRAINT delivery_assignment_driver_unique UNIQUE (assignment_id, assigned_driver_id),
    CONSTRAINT delivery_assignment_state_check CHECK (
        (
            status = 'PENDING'
            AND assignment_id IS NULL
            AND assigned_at IS NULL
            AND assigned_driver_id IS NULL
            AND completion_due_at IS NULL
            AND completed_at IS NULL
        )
        OR (
            status = 'ASSIGNED'
            AND assignment_id IS NOT NULL
            AND assigned_at IS NOT NULL
            AND assigned_driver_id IS NOT NULL
            AND completion_due_at IS NOT NULL
            AND completed_at IS NULL
        )
        OR (
            status = 'COMPLETED'
            AND assignment_id IS NOT NULL
            AND assigned_at IS NOT NULL
            AND assigned_driver_id IS NOT NULL
            AND completion_due_at IS NOT NULL
            AND completed_at IS NOT NULL
        )
    )
);

CREATE INDEX delivery_city_status_requested_at_idx
    ON deliveries(delivery_city, status, requested_at);

ALTER TABLE drivers
    ADD CONSTRAINT driver_active_assignment_fk
    FOREIGN KEY (active_assignment_id, driver_id)
    REFERENCES deliveries(assignment_id, assigned_driver_id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE simulator_dispatch (
    dispatch_id TEXT PRIMARY KEY,
    order_id TEXT NOT NULL REFERENCES deliveries(order_id),
    driver_id TEXT NOT NULL REFERENCES drivers(driver_id),
    completion_due_at TIMESTAMPTZ NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'IN_PROGRESS', 'DISPATCHED', 'EXHAUSTED')),
    attempt_count INTEGER NOT NULL CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ,
    lease_until TIMESTAMPTZ,
    lease_token TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    dispatched_at TIMESTAMPTZ,
    last_error TEXT,
    CONSTRAINT simulator_dispatch_lease_state_check CHECK (
        (status = 'IN_PROGRESS' AND lease_until IS NOT NULL AND lease_token IS NOT NULL)
        OR (status <> 'IN_PROGRESS' AND lease_until IS NULL AND lease_token IS NULL)
    ),
    CONSTRAINT simulator_dispatch_retry_state_check CHECK (
        (status IN ('PENDING', 'IN_PROGRESS') AND next_attempt_at IS NOT NULL)
        OR (status IN ('DISPATCHED', 'EXHAUSTED') AND next_attempt_at IS NULL)
    ),
    CONSTRAINT simulator_dispatch_completion_state_check CHECK (
        (status = 'DISPATCHED' AND dispatched_at IS NOT NULL)
        OR (status <> 'DISPATCHED' AND dispatched_at IS NULL)
    )
);

CREATE INDEX simulator_dispatch_due_idx
    ON simulator_dispatch(status, next_attempt_at, created_at);

CREATE INDEX simulator_dispatch_lease_idx
    ON simulator_dispatch(status, lease_until);

CREATE TABLE driver_transitions (
    transition_id TEXT PRIMARY KEY,
    driver_id TEXT NOT NULL REFERENCES drivers(driver_id),
    expected_state TEXT CHECK (expected_state IN ('RED', 'GREEN', 'YELLOW')),
    expected_state_version BIGINT NOT NULL CHECK (expected_state_version >= 0),
    target_state TEXT NOT NULL CHECK (target_state IN ('RED', 'GREEN', 'YELLOW')),
    occurred_at TIMESTAMPTZ NOT NULL,
    next_transition_at TIMESTAMPTZ
);
