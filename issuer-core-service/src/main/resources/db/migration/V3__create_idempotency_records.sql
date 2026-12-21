CREATE TABLE idempotency_records (
    id UUID NOT NULL,
    actor_id VARCHAR(128) NOT NULL,
    operation_type VARCHAR(80) NOT NULL,
    resource_key VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    response_status INTEGER NOT NULL,
    response_snapshot TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_idempotency_records PRIMARY KEY (id),
    CONSTRAINT uk_idempotency_records_scope_key UNIQUE (actor_id, operation_type, resource_key, idempotency_key),
    CONSTRAINT ck_idempotency_records_key_length CHECK (CHAR_LENGTH(idempotency_key) BETWEEN 16 AND 128),
    CONSTRAINT ck_idempotency_records_hash_length CHECK (CHAR_LENGTH(request_hash) = 64),
    CONSTRAINT ck_idempotency_records_success_status CHECK (response_status BETWEEN 200 AND 299)
);
