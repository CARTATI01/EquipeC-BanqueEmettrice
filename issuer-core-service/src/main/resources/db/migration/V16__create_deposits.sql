CREATE TABLE deposits (
    id UUID PRIMARY KEY,
    bank_account_id UUID NOT NULL REFERENCES bank_accounts (id),
    operation_id TEXT NOT NULL CHECK (TRIM(operation_id) <> ''),
    amount NUMERIC NOT NULL CHECK (
        amount > 0 AND amount <= 92233720368547758.07 AND amount = ROUND(amount, 2)
    ),
    currency VARCHAR(3) NOT NULL CHECK (currency = 'MAD'),
    performed_by UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_deposits_account_operation UNIQUE (bank_account_id, operation_id)
);

ALTER TABLE audit_events DROP CONSTRAINT ck_audit_action;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_action CHECK (action IN (
    'ACCOUNT_OPENING', 'ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING',
    'ACCOUNT_LIST_VIEW', 'ACCOUNT_VIEW', 'ACCOUNT_BALANCE_VIEW', 'ACCOUNT_DEPOSIT'
));
