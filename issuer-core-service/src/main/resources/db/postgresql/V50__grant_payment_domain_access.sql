REVOKE ALL ON fund_reservations, otp_challenges, refunds, reversals, limit_usages FROM PUBLIC, issuer_core_app;
GRANT SELECT, INSERT ON fund_reservations, otp_challenges, refunds, reversals, limit_usages TO issuer_core_app;
GRANT UPDATE (status, captured_at, released_at, version) ON fund_reservations TO issuer_core_app;
GRANT UPDATE (status, attempt_count, verified_at, version) ON otp_challenges TO issuer_core_app;
GRANT UPDATE (reserved_amount, captured_amount, updated_at, version) ON limit_usages TO issuer_core_app;
