-- Composite references ensure that the batch and the B occurrence share one file.
ALTER TABLE reconciliation_batches ADD CONSTRAINT uk_batch_file_pair UNIQUE (id, file_pk);
ALTER TABLE compensation_entries ADD CONSTRAINT uk_entry_file_pair UNIQUE (id, file_pk);

CREATE TABLE reconciliation_results (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL,
    file_pk UUID NOT NULL,
    entry_id UUID,
    funding_source_id TEXT,
    operation_id TEXT,
    transaction_id TEXT,
    entry_type VARCHAR(16),
    direction VARCHAR(8),
    transaction_status VARCHAR(16),
    amount_cents BIGINT,
    currency VARCHAR(3),
    ledger_created_at TIMESTAMP WITH TIME ZONE,
    matched BOOLEAN NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    FOREIGN KEY (batch_id, file_pk) REFERENCES reconciliation_batches(id, file_pk),
    FOREIGN KEY (entry_id, file_pk) REFERENCES compensation_entries(id, file_pk),
    UNIQUE (batch_id, entry_id),
    UNIQUE (batch_id, funding_source_id, entry_type, operation_id),
    UNIQUE (id, matched),
    CHECK (entry_id IS NOT NULL OR operation_id IS NOT NULL),
    CHECK (NOT matched OR (entry_id IS NOT NULL AND operation_id IS NOT NULL)),
    CHECK (
        (operation_id IS NULL AND transaction_id IS NULL AND funding_source_id IS NULL
         AND entry_type IS NULL AND direction IS NULL AND transaction_status IS NULL
         AND amount_cents IS NULL AND currency IS NULL AND ledger_created_at IS NULL)
        OR
        (operation_id IS NOT NULL AND CHAR_LENGTH(TRIM(operation_id)) > 0
         AND transaction_id IS NOT NULL AND CHAR_LENGTH(TRIM(transaction_id)) > 0
         AND funding_source_id IS NOT NULL AND CHAR_LENGTH(TRIM(funding_source_id)) > 0
         AND entry_type IS NOT NULL AND direction IS NOT NULL
         AND ((entry_type = 'CAPTURE' AND direction = 'DEBIT') OR (entry_type = 'REFUND' AND direction = 'CREDIT'))
         AND transaction_status IS NOT NULL AND transaction_status IN ('CAPTUREE','REMBOURSEE')
         AND amount_cents IS NOT NULL AND amount_cents >= 0
         AND currency IS NOT NULL AND CHAR_LENGTH(currency) = 3 AND CHAR_LENGTH(TRIM(currency)) > 0
         AND ledger_created_at IS NOT NULL)
    )
);
CREATE INDEX ix_results_batch ON reconciliation_results(batch_id, id);

CREATE TABLE reconciliation_discrepancies (
    id UUID PRIMARY KEY,
    result_id UUID NOT NULL,
    result_matched BOOLEAN DEFAULT FALSE NOT NULL CHECK (result_matched = FALSE),
    FOREIGN KEY (result_id, result_matched) REFERENCES reconciliation_results(id, matched),
    type VARCHAR(32) NOT NULL CHECK (type IN (
        'MISSING_IN_ISSUER','MISSING_IN_CLEARING','AMOUNT_MISMATCH','DUPLICATE',
        'STATUS_MISMATCH','CURRENCY_MISMATCH','OPERATION_TYPE_MISMATCH','TRANSACTION_MISMATCH')),
    status VARCHAR(16) NOT NULL CHECK (status IN ('DETECTED','UNDER_REVIEW','CORRECTED','RESOLVED')),
    detected_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (result_id, type)
);

CREATE TABLE reconciliation_reports (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES reconciliation_batches(id),
    currency VARCHAR(3) NOT NULL CHECK (CHAR_LENGTH(currency) = 3 AND CHAR_LENGTH(TRIM(currency)) > 0),
    captured_expected_cents NUMERIC(38,0) NOT NULL CHECK (captured_expected_cents >= 0),
    refunded_expected_cents NUMERIC(38,0) NOT NULL CHECK (refunded_expected_cents >= 0),
    captured_actual_cents NUMERIC(38,0) NOT NULL CHECK (captured_actual_cents >= 0),
    refunded_actual_cents NUMERIC(38,0) NOT NULL CHECK (refunded_actual_cents >= 0),
    matched_count BIGINT NOT NULL CHECK (matched_count >= 0),
    discrepancy_count BIGINT NOT NULL CHECK (discrepancy_count >= 0),
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (batch_id, currency)
);
