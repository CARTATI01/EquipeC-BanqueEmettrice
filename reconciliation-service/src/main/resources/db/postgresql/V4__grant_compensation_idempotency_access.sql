REVOKE ALL ON compensation_import_keys FROM PUBLIC, reconciliation_app;
GRANT SELECT, INSERT ON compensation_import_keys TO reconciliation_app;
