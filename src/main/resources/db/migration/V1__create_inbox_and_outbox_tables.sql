CREATE TABLE inbox_events (
    id              UUID PRIMARY KEY,
    provider        VARCHAR(50)  NOT NULL,
    event_id        VARCHAR(128) NOT NULL,
    payload         JSONB        NOT NULL,
    received_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uq_inbox_provider_event_id
        UNIQUE (provider, event_id)
);

CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    inbox_event_id  UUID         NOT NULL REFERENCES inbox_events(id),
    provider        VARCHAR(50)  NOT NULL,
    event_id        VARCHAR(128) NOT NULL,
    target_url      TEXT         NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    attempt_count   INT          NOT NULL DEFAULT 0,
    next_retry_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error      TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at    TIMESTAMPTZ,

    CONSTRAINT chk_outbox_status
        CHECK (status IN ('PENDING', 'PUBLISHED', 'DEAD'))
);

CREATE INDEX idx_outbox_pending_retry
    ON outbox_events (next_retry_at)
    WHERE status = 'PENDING';
