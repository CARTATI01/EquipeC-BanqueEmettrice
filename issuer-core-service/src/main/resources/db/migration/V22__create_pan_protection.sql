CREATE TABLE card_pan_protections (
    card_id UUID PRIMARY KEY REFERENCES cards (id),
    format_version INTEGER NOT NULL CHECK (format_version = 1),
    aes_key_id TEXT NOT NULL CHECK (TRIM(aes_key_id) <> ''),
    nonce BYTEA NOT NULL CHECK (OCTET_LENGTH(nonce) = 12),
    ciphertext_and_tag BYTEA NOT NULL CHECK (OCTET_LENGTH(ciphertext_and_tag) = 32)
);

CREATE TABLE card_pan_fingerprints (
    id UUID PRIMARY KEY,
    card_id UUID NOT NULL REFERENCES card_pan_protections (card_id),
    hmac_key_version TEXT NOT NULL CHECK (TRIM(hmac_key_version) <> ''),
    fingerprint BYTEA NOT NULL CHECK (OCTET_LENGTH(fingerprint) = 32),
    CONSTRAINT uk_card_pan_fingerprint UNIQUE (hmac_key_version, fingerprint),
    CONSTRAINT uk_card_pan_fingerprint_version UNIQUE (card_id, hmac_key_version)
);
