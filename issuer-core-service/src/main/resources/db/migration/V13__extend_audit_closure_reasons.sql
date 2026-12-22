ALTER TABLE audit_events DROP CONSTRAINT ck_audit_business_reason;

ALTER TABLE audit_events ADD CONSTRAINT ck_audit_business_reason CHECK (
    business_reason_code IS NULL OR (
        outcome = 'SUCCESS' AND (
            (action = 'ACCOUNT_BLOCKING' AND business_reason_code IN ('OPERATIONAL_REVIEW', 'SUSPECTED_ACCOUNT_MISUSE'))
            OR (action = 'ACCOUNT_UNBLOCKING' AND business_reason_code IN ('REVIEW_COMPLETED', 'ERRONEOUS_BLOCK_CORRECTED'))
            OR (action = 'ACCOUNT_CLOSURE' AND business_reason_code IN ('CUSTOMER_REQUEST', 'BANK_INITIATIVE'))
        )
    )
);
