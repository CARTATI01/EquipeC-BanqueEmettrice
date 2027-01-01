CREATE TABLE reconciliation_audit_events (
    id UUID PRIMARY KEY,
    actor VARCHAR(12) NOT NULL CHECK (actor IN ('ADMIN', 'SWITCH', 'SYSTEM')),
    actor_id UUID,
    action VARCHAR(32) NOT NULL CHECK (action IN ('FILE_IMPORTED', 'FILE_VALIDATED', 'FILE_VALIDATION_REJECTED',
        'BATCH_LAUNCHED', 'BATCH_LAUNCH_REJECTED', 'BATCH_COMPLETED', 'BATCH_FAILED')),
    resource_type VARCHAR(24) NOT NULL CHECK (resource_type IN ('COMPENSATION_FILE', 'BATCH')),
    resource_id UUID,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    outcome VARCHAR(12) NOT NULL CHECK (outcome IN ('SUCCESS', 'REJECTED', 'FAILURE')),
    reason_code VARCHAR(48) CHECK (reason_code IN ('INVALID_INTEGRITY', 'COMPENSATION_FILE_NOT_FOUND',
        'COMPENSATION_FILE_NOT_VALIDATED', 'ACTIVE_BATCH_EXISTS', 'IDEMPOTENCY_CONFLICT',
        'ENGINE_UNAVAILABLE', 'ENGINE_FAILURE')),
    CHECK ((actor = 'ADMIN' AND actor_id IS NOT NULL) OR (actor <> 'ADMIN' AND actor_id IS NULL)),
    CHECK ((outcome = 'SUCCESS' AND reason_code IS NULL AND resource_id IS NOT NULL)
        OR (outcome <> 'SUCCESS' AND reason_code IS NOT NULL))
);

CREATE INDEX ix_reconciliation_audit_time ON reconciliation_audit_events (occurred_at DESC, id DESC);
