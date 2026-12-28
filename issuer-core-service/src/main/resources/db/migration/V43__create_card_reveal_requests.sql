CREATE TABLE card_reveal_requests (
    id UUID PRIMARY KEY,
    card_id UUID NOT NULL REFERENCES cards(id),
    client_id UUID NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT ck_card_reveal_consumed CHECK (consumed_at IS NULL OR consumed_at < expires_at)
);

CREATE TABLE card_reveal_attempts (
    id UUID PRIMARY KEY,
    client_id UUID NOT NULL,
    card_id UUID NOT NULL REFERENCES cards(id),
    attempted_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_card_reveal_attempts_client_time ON card_reveal_attempts(client_id, attempted_at);

ALTER TABLE audit_events DROP CONSTRAINT ck_audit_action;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_action CHECK (action IN (
    'ACCOUNT_OPENING', 'ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING',
    'ACCOUNT_LIST_VIEW', 'ACCOUNT_VIEW', 'ACCOUNT_BALANCE_VIEW', 'ACCOUNT_DEPOSIT',
    'ACCOUNT_OPERATIONS_VIEW', 'CARD_ISSUANCE', 'CARD_RECHARGE', 'CARD_OPPOSITION',
    'CARD_CLOSURE', 'CARD_LIST_VIEW', 'CARD_VIEW', 'CARD_PREPAID_BALANCE_VIEW', 'CARD_REVEAL'
));
ALTER TABLE audit_events DROP CONSTRAINT ck_audit_resource;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_resource CHECK (
    (action IN ('CARD_ISSUANCE', 'CARD_RECHARGE', 'CARD_OPPOSITION', 'CARD_CLOSURE', 'CARD_REVEAL')
        AND outcome = 'SUCCESS' AND resource_type = 'CARD')
    OR (action IN ('CARD_VIEW', 'CARD_PREPAID_BALANCE_VIEW') AND resource_type = 'CARD')
    OR (action IN ('ACCOUNT_LIST_VIEW', 'CARD_LIST_VIEW') AND resource_type = 'CLIENT')
    OR (action = 'ACCOUNT_OPENING' AND outcome <> 'SUCCESS' AND resource_type = 'CLIENT')
    OR ((action IN ('ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING', 'ACCOUNT_VIEW',
                   'ACCOUNT_BALANCE_VIEW', 'ACCOUNT_DEPOSIT', 'ACCOUNT_OPERATIONS_VIEW')
         OR (action = 'ACCOUNT_OPENING' AND outcome = 'SUCCESS')) AND resource_type = 'BANK_ACCOUNT')
);
