ALTER TABLE payment_transactions ADD CONSTRAINT uk_payment_source_amount UNIQUE (id, funding_source_id, amount);
ALTER TABLE payment_transactions ADD CONSTRAINT uk_payment_external_reference UNIQUE (id, transaction_id);

CREATE TABLE fund_reservations (
    id UUID PRIMARY KEY,
    payment_transaction_id UUID NOT NULL UNIQUE,
    funding_source_id UUID NOT NULL REFERENCES funding_sources(id),
    amount NUMERIC NOT NULL CHECK (amount > 0 AND amount = ROUND(amount, 2)),
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE,
    captured_at TIMESTAMP WITH TIME ZONE,
    released_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL CHECK (version >= 0),
    UNIQUE (id, payment_transaction_id),
    FOREIGN KEY (payment_transaction_id, funding_source_id, amount)
        REFERENCES payment_transactions (id, funding_source_id, amount),
    CHECK (expires_at IS NULL OR expires_at > created_at),
    CHECK (captured_at IS NULL OR captured_at >= created_at),
    CHECK (released_at IS NULL OR released_at >= created_at),
    CHECK ((status = 'ACTIVE' AND captured_at IS NULL AND released_at IS NULL)
        OR (status = 'CAPTURED' AND captured_at IS NOT NULL AND released_at IS NULL)
        OR (status = 'RELEASED' AND released_at IS NOT NULL AND captured_at IS NULL))
);
CREATE INDEX ix_reservation_source_status ON fund_reservations (funding_source_id, status);

CREATE TABLE otp_challenges (
    id UUID PRIMARY KEY,
    payment_transaction_id UUID NOT NULL UNIQUE REFERENCES payment_transactions(id),
    verifier BYTEA NOT NULL CHECK (OCTET_LENGTH(verifier) >= 32),
    key_version TEXT NOT NULL CHECK (TRIM(key_version) <> ''),
    status VARCHAR(32) NOT NULL CHECK (status IN ('PENDING','VERIFIED','EXPIRED','EXHAUSTED','INVALIDATED')),
    attempt_count INTEGER NOT NULL,
    max_attempts INTEGER NOT NULL CHECK (max_attempts > 0),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    verified_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL CHECK (version >= 0),
    CHECK (attempt_count BETWEEN 0 AND max_attempts),
    CHECK (status <> 'EXHAUSTED' OR attempt_count = max_attempts),
    CHECK (status <> 'PENDING' OR attempt_count < max_attempts),
    CHECK (expires_at > created_at),
    CHECK ((status = 'VERIFIED') = (verified_at IS NOT NULL)),
    CHECK (verified_at IS NULL OR (attempt_count > 0 AND verified_at >= created_at AND verified_at < expires_at))
);

CREATE TABLE refunds (
    id UUID PRIMARY KEY,
    payment_transaction_id UUID NOT NULL REFERENCES payment_transactions(id),
    refund_id TEXT NOT NULL CHECK (TRIM(refund_id) <> ''),
    amount NUMERIC NOT NULL CHECK (amount > 0 AND amount <= 92233720368547758.07 AND amount = ROUND(amount, 2)),
    currency TEXT NOT NULL CHECK (currency = 'MAD'),
    ledger_entry_id UUID NOT NULL UNIQUE REFERENCES ledger_entries(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (payment_transaction_id, refund_id)
);

CREATE TABLE reversals (
    id UUID PRIMARY KEY,
    transaction_id TEXT NOT NULL UNIQUE CHECK (TRIM(transaction_id) <> ''),
    payment_transaction_id UUID UNIQUE,
    fund_reservation_id UUID UNIQUE,
    operation_id TEXT NOT NULL CHECK (TRIM(operation_id) <> ''),
    reason VARCHAR(32) NOT NULL CHECK (reason IN ('ISSUER_TIMEOUT','MERCHANT_CANCELLATION')),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CHECK (fund_reservation_id IS NULL OR payment_transaction_id IS NOT NULL),
    FOREIGN KEY (payment_transaction_id, transaction_id) REFERENCES payment_transactions(id, transaction_id),
    FOREIGN KEY (fund_reservation_id, payment_transaction_id) REFERENCES fund_reservations(id, payment_transaction_id)
);

CREATE TABLE limit_usages (
    id UUID PRIMARY KEY,
    card_id UUID NOT NULL REFERENCES cards(id),
    period_type VARCHAR(32) NOT NULL CHECK (period_type IN ('DAILY','MONTHLY')),
    period_start TIMESTAMP WITH TIME ZONE NOT NULL,
    period_end TIMESTAMP WITH TIME ZONE NOT NULL,
    reserved_amount NUMERIC NOT NULL CHECK (reserved_amount >= 0 AND reserved_amount = ROUND(reserved_amount, 2)),
    captured_amount NUMERIC NOT NULL CHECK (captured_amount >= 0 AND captured_amount = ROUND(captured_amount, 2)),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL CHECK (version >= 0),
    CHECK (period_end > period_start),
    CHECK (reserved_amount + captured_amount <= 92233720368547758.07),
    UNIQUE (card_id, period_type, period_start)
);
