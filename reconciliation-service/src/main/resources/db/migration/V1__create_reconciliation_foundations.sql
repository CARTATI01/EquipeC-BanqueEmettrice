CREATE TABLE compensation_files (
    id UUID PRIMARY KEY,
    file_id TEXT NOT NULL,
    business_date DATE NOT NULL,
    received_at TIMESTAMP WITH TIME ZONE NOT NULL,
    entry_count INTEGER NOT NULL CHECK (entry_count >= 0),
    status VARCHAR(16) NOT NULL CHECK (status IN ('RECEIVED', 'VALIDATED', 'REJECTED')),
    version BIGINT NOT NULL,
    CONSTRAINT uk_compensation_file_id UNIQUE (file_id),
    CHECK (CHAR_LENGTH(TRIM(file_id)) > 0)
);

CREATE TABLE compensation_entries (
    id UUID PRIMARY KEY,
    file_pk UUID NOT NULL REFERENCES compensation_files(id),
    position INTEGER NOT NULL CHECK (position >= 0),
    operation_id TEXT NOT NULL CHECK (CHAR_LENGTH(TRIM(operation_id)) > 0),
    transaction_id TEXT NOT NULL CHECK (CHAR_LENGTH(TRIM(transaction_id)) > 0),
    amount_cents BIGINT NOT NULL CHECK (amount_cents >= 0),
    currency VARCHAR(3) NOT NULL CHECK (CHAR_LENGTH(currency) = 3),
    type VARCHAR(16) NOT NULL CHECK (type IN ('CAPTURE', 'REFUND')),
    CONSTRAINT uk_compensation_entry_position UNIQUE (file_pk, position)
);

CREATE TABLE reconciliation_batches (
    id UUID PRIMARY KEY,
    file_pk UUID NOT NULL REFERENCES compensation_files(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE,
    status VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT ck_reconciliation_batch_state CHECK (
        (status = 'PENDING' AND started_at IS NULL AND finished_at IS NULL)
        OR (status = 'RUNNING' AND started_at IS NOT NULL AND finished_at IS NULL)
        OR (status IN ('COMPLETED', 'FAILED') AND started_at IS NOT NULL AND finished_at IS NOT NULL)
    ),
    CHECK (started_at >= created_at),
    CHECK (finished_at >= started_at)
);
CREATE INDEX ix_reconciliation_batch_history ON reconciliation_batches(file_pk, created_at DESC, id DESC);
