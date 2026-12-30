REVOKE ALL ON TABLE payment_transactions FROM PUBLIC, issuer_core_app;
GRANT SELECT, INSERT ON TABLE payment_transactions TO issuer_core_app;
GRANT UPDATE (card_id, funding_source_id, status, decision_code,
              capture_ledger_entry_id, authorized_at, captured_at, cancelled_at, version)
    ON TABLE payment_transactions TO issuer_core_app;
