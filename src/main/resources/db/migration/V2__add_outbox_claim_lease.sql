ALTER TABLE outbox_events
    DROP CONSTRAINT chk_outbox_status;

ALTER TABLE outbox_events
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN claim_token UUID;

ALTER TABLE outbox_events
    ADD CONSTRAINT chk_outbox_status
        CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'DEAD'));

CREATE INDEX idx_outbox_processing_lease
    ON outbox_events (lease_until)
    WHERE status = 'PROCESSING';
