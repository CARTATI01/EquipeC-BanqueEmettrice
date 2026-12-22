ALTER TABLE audit_events ADD COLUMN business_reason_code VARCHAR(32);

ALTER TABLE audit_events ADD CONSTRAINT ck_audit_business_reason CHECK (
    business_reason_code IS NULL OR (
        outcome = 'SUCCESS' AND (
            (action = 'ACCOUNT_BLOCKING' AND business_reason_code IN ('OPERATIONAL_REVIEW', 'SUSPECTED_ACCOUNT_MISUSE'))
            OR (action = 'ACCOUNT_UNBLOCKING' AND business_reason_code IN ('REVIEW_COMPLETED', 'ERRONEOUS_BLOCK_CORRECTED'))
        )
    )
);
