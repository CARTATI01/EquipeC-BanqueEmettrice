CREATE TABLE prepaid_recharges (
    id UUID PRIMARY KEY,
    prepaid_balance_id UUID NOT NULL REFERENCES prepaid_balances (id),
    operation_id TEXT NOT NULL CHECK (TRIM(operation_id) <> ''),
    amount NUMERIC NOT NULL CHECK (
        amount > 0 AND amount <= 92233720368547758.07 AND amount = ROUND(amount, 2)
    ),
    currency VARCHAR(3) NOT NULL CHECK (currency = 'MAD'),
    performed_by UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_prepaid_recharges_operation UNIQUE (prepaid_balance_id, operation_id)
);

ALTER TABLE audit_events DROP CONSTRAINT ck_audit_action;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_action CHECK (action IN (
    'ACCOUNT_OPENING', 'ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING',
    'ACCOUNT_LIST_VIEW', 'ACCOUNT_VIEW', 'ACCOUNT_BALANCE_VIEW', 'ACCOUNT_DEPOSIT',
    'ACCOUNT_OPERATIONS_VIEW', 'CARD_ISSUANCE', 'CARD_RECHARGE'
));

ALTER TABLE audit_events DROP CONSTRAINT ck_audit_resource;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_resource CHECK (
    (action IN ('CARD_ISSUANCE', 'CARD_RECHARGE') AND outcome = 'SUCCESS' AND resource_type = 'CARD')
    OR (action = 'ACCOUNT_LIST_VIEW' AND resource_type = 'CLIENT')
    OR (action = 'ACCOUNT_OPENING' AND outcome <> 'SUCCESS' AND resource_type = 'CLIENT')
    OR ((action NOT IN ('ACCOUNT_OPENING', 'ACCOUNT_LIST_VIEW', 'CARD_ISSUANCE', 'CARD_RECHARGE')
         OR (action = 'ACCOUNT_OPENING' AND outcome = 'SUCCESS')) AND resource_type = 'BANK_ACCOUNT')
);
