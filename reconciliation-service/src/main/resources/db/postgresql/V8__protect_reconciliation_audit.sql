REVOKE ALL ON reconciliation_audit_events FROM PUBLIC, reconciliation_app;
GRANT SELECT, INSERT ON reconciliation_audit_events TO reconciliation_app;
