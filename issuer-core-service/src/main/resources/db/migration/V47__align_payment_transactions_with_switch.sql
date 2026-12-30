-- Reject incompatible historical rows instead of inventing a merchant or a decision.
ALTER TABLE payment_transactions ALTER COLUMN merchant_id SET NOT NULL;
ALTER TABLE payment_transactions ADD CONSTRAINT uk_payment_transaction_id UNIQUE (transaction_id);
DROP INDEX ix_payment_transaction_id;
ALTER TABLE payment_transactions ADD CONSTRAINT ck_payment_channel
    CHECK (channel IN ('ONLINE', 'TERMINAL', 'MOBILE_WALLET'));

ALTER TABLE payment_transactions DROP CONSTRAINT ck_payment_decision;
ALTER TABLE payment_transactions DROP CONSTRAINT ck_payment_authorization;
ALTER TABLE payment_transactions DROP CONSTRAINT ck_payment_cancellation;

-- V45 stored the authorization code on successful authorization, even after cancellation.
ALTER TABLE payment_transactions RENAME COLUMN decision_code TO authorization_code;
ALTER TABLE payment_transactions ADD COLUMN decision_reason TEXT;
UPDATE payment_transactions SET decision_reason = authorization_code, authorization_code = NULL
    WHERE status = 'REFUSEE';

ALTER TABLE payment_transactions ADD CONSTRAINT ck_payment_decision CHECK (
    (status = 'EN_ATTENTE' AND (decision_reason IS NULL OR decision_reason = 'OTP_REQUIRED'))
    OR (status = 'REFUSEE' AND decision_reason IS NOT NULL AND decision_reason IN (
        'INSUFFICIENT_FUNDS', 'CARD_BLOCKED', 'CARD_EXPIRED', 'LIMIT_EXCEEDED',
        'INVALID_OTP', 'FRAUD_SUSPECTED', 'BANK_UNAVAILABLE'))
    OR (status = 'ANNULEE' AND decision_reason IS NOT NULL
        AND decision_reason IN ('ISSUER_TIMEOUT', 'MERCHANT_CANCELLATION'))
    OR (status IN ('AUTORISEE', 'CAPTUREE', 'REMBOURSEE') AND decision_reason IS NULL)
);
ALTER TABLE payment_transactions ADD CONSTRAINT ck_payment_authorization CHECK (
    (status = 'ANNULEE' OR
        (authorized_at IS NOT NULL) = (status IN ('AUTORISEE', 'CAPTUREE', 'REMBOURSEE')))
    AND (authorized_at IS NULL OR authorized_at >= created_at)
    AND (authorization_code IS NULL OR authorized_at IS NOT NULL)
);
ALTER TABLE payment_transactions ADD CONSTRAINT ck_payment_cancellation CHECK (
    (cancelled_at IS NOT NULL) = (status = 'ANNULEE')
    AND (cancelled_at IS NULL OR cancelled_at >= COALESCE(authorized_at, created_at))
);
