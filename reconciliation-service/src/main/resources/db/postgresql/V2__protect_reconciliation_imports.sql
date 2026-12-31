REVOKE ALL ON compensation_files, compensation_entries, reconciliation_batches FROM PUBLIC, reconciliation_app;
GRANT SELECT, INSERT ON compensation_files, compensation_entries, reconciliation_batches TO reconciliation_app;
GRANT UPDATE (status, version) ON compensation_files TO reconciliation_app;
GRANT UPDATE (status, started_at, finished_at, version) ON reconciliation_batches TO reconciliation_app;

CREATE FUNCTION check_compensation_entry_position() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.compensation_files WHERE id = NEW.file_pk AND NEW.position < entry_count) THEN
        RAISE EXCEPTION 'Compensation entry outside declared positions' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER check_compensation_entry_position
BEFORE INSERT ON compensation_entries
FOR EACH ROW EXECUTE FUNCTION check_compensation_entry_position();

CREATE FUNCTION check_compensation_file_complete() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF (SELECT count(*) FROM public.compensation_entries WHERE file_pk = NEW.id) <> NEW.entry_count THEN
        RAISE EXCEPTION 'Incomplete compensation file' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER check_compensation_file_complete
AFTER INSERT ON compensation_files
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION check_compensation_file_complete();

CREATE FUNCTION check_compensation_file_state() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NEW.status = 'RECEIVED' THEN
        RETURN NEW;
    ELSIF TG_OP = 'UPDATE' AND OLD.status = 'RECEIVED' AND NEW.status IN ('VALIDATED', 'REJECTED') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid compensation file transition' USING ERRCODE = '23514';
END
$$;

CREATE TRIGGER check_compensation_file_state
BEFORE INSERT OR UPDATE ON compensation_files
FOR EACH ROW EXECUTE FUNCTION check_compensation_file_state();

CREATE FUNCTION check_reconciliation_batch_state() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NEW.status = 'PENDING' THEN
        RETURN NEW;
    ELSIF TG_OP = 'UPDATE' AND (
        (OLD.status = 'PENDING' AND NEW.status = 'RUNNING')
        OR (OLD.status = 'RUNNING' AND NEW.status IN ('COMPLETED', 'FAILED')
            AND NEW.started_at = OLD.started_at)
    ) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid reconciliation batch transition' USING ERRCODE = '23514';
END
$$;

CREATE TRIGGER check_reconciliation_batch_state
BEFORE INSERT OR UPDATE ON reconciliation_batches
FOR EACH ROW EXECUTE FUNCTION check_reconciliation_batch_state();
