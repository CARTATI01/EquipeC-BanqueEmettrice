REVOKE ALL ON discrepancy_resolutions FROM PUBLIC, reconciliation_app;
GRANT INSERT ON discrepancy_resolutions TO reconciliation_app;
GRANT SELECT (discrepancy_id, actor_id, key_hash, request_hash) ON discrepancy_resolutions TO reconciliation_app;
GRANT UPDATE (status) ON reconciliation_discrepancies TO reconciliation_app;

ALTER TABLE reconciliation_discrepancies DROP CONSTRAINT ck_initial_discrepancy_status;

CREATE FUNCTION check_discrepancy_transition() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF TG_OP = 'INSERT' AND NEW.status = 'DETECTED' THEN
        RETURN NEW;
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.status = 'DETECTED' AND NEW.status = 'RESOLVED'
       AND EXISTS (SELECT 1 FROM public.discrepancy_resolutions WHERE discrepancy_id = NEW.id) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid discrepancy transition' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER enforce_discrepancy_transition BEFORE INSERT OR UPDATE ON reconciliation_discrepancies
    FOR EACH ROW EXECUTE FUNCTION check_discrepancy_transition();

CREATE FUNCTION check_resolution_complete() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.reconciliation_discrepancies
                  WHERE id = NEW.discrepancy_id AND status = 'RESOLVED' AND detected_at <= NEW.resolved_at) THEN
        RAISE EXCEPTION 'Incomplete discrepancy resolution' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER enforce_resolution_complete AFTER INSERT ON discrepancy_resolutions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_resolution_complete();
