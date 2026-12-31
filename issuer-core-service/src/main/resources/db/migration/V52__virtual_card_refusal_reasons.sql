ALTER TABLE payment_transactions DROP CONSTRAINT ck_payment_decision;
ALTER TABLE payment_transactions ADD CONSTRAINT ck_payment_decision CHECK (
    (status = 'EN_ATTENTE' AND (decision_reason IS NULL OR decision_reason = 'OTP_REQUIRED'))
    OR (status = 'REFUSEE' AND decision_reason IS NOT NULL AND decision_reason IN (
        'INSUFFICIENT_FUNDS', 'CARD_BLOCKED', 'CARD_EXPIRED', 'LIMIT_EXCEEDED',
        'INVALID_OTP', 'FRAUD_SUSPECTED', 'BANK_UNAVAILABLE',
        'CARD_ALREADY_USED', 'MERCHANT_NOT_ALLOWED', 'VIRTUAL_BUDGET_EXCEEDED'))
    OR (status = 'ANNULEE' AND decision_reason IS NOT NULL
        AND decision_reason IN ('ISSUER_TIMEOUT', 'MERCHANT_CANCELLATION'))
    OR (status IN ('AUTORISEE', 'CAPTUREE', 'REMBOURSEE') AND decision_reason IS NULL)
);
