REVOKE ALL ON reconciliation_batch_launch_keys FROM PUBLIC, reconciliation_app;
GRANT SELECT, INSERT ON reconciliation_batch_launch_keys TO reconciliation_app;

CREATE UNIQUE INDEX uk_reconciliation_active_batch
ON reconciliation_batches(file_pk) WHERE status IN ('PENDING', 'RUNNING');
