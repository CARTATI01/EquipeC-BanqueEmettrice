CREATE TABLE discrepancy_resolutions (
    discrepancy_id UUID PRIMARY KEY REFERENCES reconciliation_discrepancies(id),
    actor_id UUID NOT NULL,
    resolved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    justification TEXT NOT NULL CHECK (CHAR_LENGTH(TRIM(justification)) > 0),
    key_hash VARCHAR(64) NOT NULL CHECK (CHAR_LENGTH(key_hash) = 64),
    request_hash VARCHAR(64) NOT NULL CHECK (CHAR_LENGTH(request_hash) = 64),
    UNIQUE (actor_id, key_hash)
);
