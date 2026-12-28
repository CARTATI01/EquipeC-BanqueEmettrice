ALTER TABLE ledger_entries DROP CONSTRAINT ck_ledger_entries_direction;
ALTER TABLE ledger_entries ADD CONSTRAINT ck_ledger_entries_direction CHECK (
    (entry_type IN ('CAPTURE', 'CLOSURE') AND direction = 'DEBIT') OR
    (entry_type IN ('DEPOSIT', 'RECHARGE', 'REFUND') AND direction = 'CREDIT')
);

ALTER TABLE ledger_entries DROP CONSTRAINT ck_ledger_entries_transaction_id;
ALTER TABLE ledger_entries ADD CONSTRAINT ck_ledger_entries_transaction_id CHECK (
    (entry_type IN ('CAPTURE', 'REFUND') AND transaction_id IS NOT NULL AND TRIM(transaction_id) <> '') OR
    (entry_type IN ('DEPOSIT', 'RECHARGE', 'CLOSURE') AND transaction_id IS NULL)
);
