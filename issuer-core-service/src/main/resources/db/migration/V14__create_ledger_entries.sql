CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    funding_source_id UUID NOT NULL REFERENCES funding_sources (id),
    operation_id TEXT NOT NULL,
    transaction_id TEXT,
    amount NUMERIC NOT NULL,
    currency VARCHAR(3) NOT NULL,
    direction VARCHAR(6) NOT NULL,
    entry_type VARCHAR(8) NOT NULL,
    original_entry_id UUID REFERENCES ledger_entries (id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_ledger_entries_source_type_operation UNIQUE (funding_source_id, entry_type, operation_id),
    CONSTRAINT ck_ledger_entries_amount CHECK (
        amount > 0 AND amount <= 92233720368547758.07 AND amount = ROUND(amount, 2)
    ),
    CONSTRAINT ck_ledger_entries_currency CHECK (currency = 'MAD'),
    CONSTRAINT ck_ledger_entries_direction CHECK (
        (entry_type = 'CAPTURE' AND direction = 'DEBIT') OR
        (entry_type IN ('DEPOSIT', 'RECHARGE', 'REFUND') AND direction = 'CREDIT')
    ),
    CONSTRAINT ck_ledger_entries_operation_id CHECK (TRIM(operation_id) <> ''),
    CONSTRAINT ck_ledger_entries_transaction_id CHECK (
        (entry_type IN ('CAPTURE', 'REFUND') AND transaction_id IS NOT NULL AND TRIM(transaction_id) <> '') OR
        (entry_type IN ('DEPOSIT', 'RECHARGE') AND transaction_id IS NULL)
    ),
    CONSTRAINT ck_ledger_entries_original CHECK (
        (entry_type = 'REFUND' AND original_entry_id IS NOT NULL AND original_entry_id <> id) OR
        (entry_type <> 'REFUND' AND original_entry_id IS NULL)
    )
);

CREATE INDEX ix_ledger_entries_source_history ON ledger_entries (funding_source_id, created_at, id);
CREATE INDEX ix_ledger_entries_original ON ledger_entries (original_entry_id);
CREATE INDEX ix_ledger_entries_source_transaction ON ledger_entries (funding_source_id, transaction_id, entry_type);
