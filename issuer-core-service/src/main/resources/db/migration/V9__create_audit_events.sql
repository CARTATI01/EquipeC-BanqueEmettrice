CREATE TABLE audit_events (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL,
    actor_role VARCHAR(16) NOT NULL,
    action VARCHAR(32) NOT NULL,
    resource_type VARCHAR(24) NOT NULL,
    resource_id UUID NOT NULL,
    transaction_id VARCHAR(128),
    reason_code VARCHAR(32),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    CONSTRAINT ck_audit_actor_role CHECK (actor_role IN ('AGENT', 'ADMIN', 'CLIENT')),
    CONSTRAINT ck_audit_action CHECK (action IN ('ACCOUNT_OPENING', 'ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING')),
    CONSTRAINT ck_audit_outcome_reason CHECK (
        (outcome = 'SUCCESS' AND reason_code IS NULL)
        OR (outcome = 'REJECTED' AND reason_code IS NOT NULL AND reason_code = 'BUSINESS_RULE_REJECTED')
        OR (outcome = 'FAILURE' AND reason_code IS NOT NULL AND reason_code = 'TECHNICAL_FAILURE')
    ),
    CONSTRAINT ck_audit_resource CHECK (
        (action = 'ACCOUNT_OPENING' AND outcome <> 'SUCCESS' AND resource_type = 'CLIENT')
        OR ((action <> 'ACCOUNT_OPENING' OR outcome = 'SUCCESS') AND resource_type = 'BANK_ACCOUNT')
    ),
    CONSTRAINT ck_audit_transaction_id CHECK (transaction_id IS NULL OR CHAR_LENGTH(TRIM(transaction_id)) > 0)
);

CREATE INDEX ix_audit_events_time ON audit_events (occurred_at DESC, id DESC);
CREATE INDEX ix_audit_events_resource ON audit_events (resource_type, resource_id, occurred_at DESC, id DESC);
CREATE INDEX ix_audit_events_transaction ON audit_events (transaction_id, occurred_at DESC, id DESC);
