CREATE TABLE reconciliation_batch_launch_keys (
    actor_id UUID NOT NULL,
    key_hash VARCHAR(64) NOT NULL CHECK (CHAR_LENGTH(key_hash) = 64),
    batch_id UUID NOT NULL REFERENCES reconciliation_batches(id),
    CONSTRAINT pk_reconciliation_batch_launch_keys PRIMARY KEY (actor_id, key_hash)
);
