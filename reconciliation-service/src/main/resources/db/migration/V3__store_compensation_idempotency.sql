CREATE TABLE compensation_import_keys (
    idempotency_key_hash VARCHAR(64) NOT NULL CHECK (CHAR_LENGTH(idempotency_key_hash) = 64),
    file_pk UUID NOT NULL REFERENCES compensation_files(id),
    content_hash VARCHAR(64) NOT NULL CHECK (CHAR_LENGTH(content_hash) = 64),
    CONSTRAINT pk_compensation_import_keys PRIMARY KEY (idempotency_key_hash)
);
CREATE INDEX ix_compensation_import_keys_file ON compensation_import_keys(file_pk);
