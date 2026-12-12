-- M1.3 Kitchen and printing (docs/requirements/m1.3-scope.md, ADR-003, ADR-009).
-- The kot / kot_line tables came with V10 (M1.2); this adds the station heartbeat state and the print queue.

-- ---------------------------------------------------------------- Station heartbeat (P1-KDS-06)
-- One row per kitchen station that has ever sent a heartbeat. `online` is flipped by the heartbeat call (true) and by
-- the offline scheduler (false, after 30 s without a heartbeat); no row = UNKNOWN (grey dot on the POS).
CREATE TABLE station_status (
    kitchen_station_id uuid PRIMARY KEY REFERENCES kitchen_station (id),
    branch_id          uuid        NOT NULL REFERENCES branch (id),
    terminal_id        uuid        REFERENCES terminal (id),
    last_heartbeat_at  timestamptz NOT NULL,
    online             boolean     NOT NULL,
    updated_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_station_status_online ON station_status (last_heartbeat_at) WHERE online;

-- ---------------------------------------------------------------- Print queue (P1-BILL-05, ADR-009)
-- One job per receipt (or test receipt) for one POS terminal's print agent. The payload is the receipt document the
-- agent renders to ESC/POS. QUEUED -> SENT (pushed to the connected agent) -> PRINTED | FAILED; FAILED can be retried.
CREATE TABLE print_job (
    id          uuid PRIMARY KEY,
    branch_id   uuid         NOT NULL REFERENCES branch (id),
    terminal_id uuid         NOT NULL REFERENCES terminal (id),
    type        varchar(12)  NOT NULL CHECK (type IN ('RECEIPT','TEST','X_REPORT','Z_REPORT','SHIFT_CLOSE')),
    status      varchar(10)  NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','SENT','PRINTED','FAILED')),
    payload     jsonb        NOT NULL,
    attempts    int          NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    error       varchar(500),
    sent_at     timestamptz,
    printed_at  timestamptz,
    version     int          NOT NULL DEFAULT 0,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    updated_at  timestamptz  NOT NULL DEFAULT now(),
    created_by  uuid,
    updated_by  uuid
);
CREATE INDEX ix_print_job_terminal ON print_job (terminal_id, created_at DESC);
CREATE INDEX ix_print_job_open ON print_job (terminal_id, created_at) WHERE status IN ('QUEUED','SENT');
