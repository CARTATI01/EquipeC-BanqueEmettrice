REVOKE ALL ON reconciliation_results, reconciliation_discrepancies, reconciliation_reports
    FROM PUBLIC, reconciliation_app;
GRANT SELECT, INSERT ON reconciliation_results, reconciliation_discrepancies, reconciliation_reports
    TO reconciliation_app;

-- The application can only create initial observations, not resolve them.
ALTER TABLE reconciliation_discrepancies ADD CONSTRAINT ck_initial_discrepancy_status
    CHECK (status = 'DETECTED');

CREATE FUNCTION verify_matched_result() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF NEW.matched AND NOT EXISTS (
        SELECT 1 FROM public.compensation_entries e
        WHERE e.id = NEW.entry_id AND e.file_pk = NEW.file_pk
          AND e.operation_id = NEW.operation_id AND e.transaction_id = NEW.transaction_id
          AND e.type = NEW.entry_type AND e.amount_cents = NEW.amount_cents AND e.currency = NEW.currency
    ) THEN
        RAISE EXCEPTION 'Inconsistent matched result' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER check_matched_result BEFORE INSERT ON reconciliation_results
    FOR EACH ROW EXECUTE FUNCTION verify_matched_result();
