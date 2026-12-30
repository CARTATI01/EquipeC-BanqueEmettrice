CREATE TABLE payment_transactions (
    id UUID PRIMARY KEY,
    transaction_id TEXT NOT NULL CHECK (TRIM(transaction_id) <> ''),
    card_id UUID REFERENCES cards (id),
    funding_source_id UUID REFERENCES funding_sources (id),
    amount NUMERIC NOT NULL,
    currency VARCHAR(3) NOT NULL CHECK (currency = 'MAD'),
    channel TEXT NOT NULL CHECK (TRIM(channel) <> ''),
    merchant_id TEXT CHECK (merchant_id IS NULL OR TRIM(merchant_id) <> ''),
    status VARCHAR(10) NOT NULL,
    decision_code TEXT CHECK (decision_code IS NULL OR TRIM(decision_code) <> ''),
    capture_ledger_entry_id UUID REFERENCES ledger_entries (id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    authorized_at TIMESTAMP WITH TIME ZONE,
    captured_at TIMESTAMP WITH TIME ZONE,
    cancelled_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL CHECK (version >= 0),
    CONSTRAINT uk_payment_transactions_capture UNIQUE (capture_ledger_entry_id),
    CONSTRAINT ck_payment_amount CHECK (
        amount > 0 AND amount <= 92233720368547758.07 AND amount = ROUND(amount, 2)
    ),
    CONSTRAINT ck_payment_status CHECK (
        status IN ('EN_ATTENTE', 'AUTORISEE', 'REFUSEE', 'ANNULEE', 'CAPTUREE', 'REMBOURSEE')
    ),
    CONSTRAINT ck_payment_instrument CHECK (
        (card_id IS NULL) = (funding_source_id IS NULL)
        AND (authorized_at IS NULL OR card_id IS NOT NULL)
    ),
    CONSTRAINT ck_payment_decision CHECK (
        (status <> 'REFUSEE' OR decision_code IS NOT NULL)
        AND (status <> 'EN_ATTENTE' OR decision_code IS NULL)
    ),
    CONSTRAINT ck_payment_authorization CHECK (
        (authorized_at IS NOT NULL) = (status IN ('AUTORISEE', 'ANNULEE', 'CAPTUREE', 'REMBOURSEE'))
        AND (authorized_at IS NULL OR authorized_at >= created_at)
    ),
    CONSTRAINT ck_payment_capture CHECK (
        (captured_at IS NOT NULL) = (status IN ('CAPTUREE', 'REMBOURSEE'))
        AND (capture_ledger_entry_id IS NULL) = (captured_at IS NULL)
        AND (captured_at IS NULL OR captured_at >= authorized_at)
    ),
    CONSTRAINT ck_payment_cancellation CHECK (
        (cancelled_at IS NOT NULL) = (status = 'ANNULEE')
        AND (cancelled_at IS NULL OR cancelled_at >= authorized_at)
    )
);

CREATE INDEX ix_payment_transaction_id ON payment_transactions (transaction_id);
CREATE INDEX ix_payment_card_history ON payment_transactions (card_id, created_at DESC, id DESC);
CREATE INDEX ix_payment_source_status ON payment_transactions (funding_source_id, status);
CREATE INDEX ix_payment_card_status ON payment_transactions (card_id, status);
