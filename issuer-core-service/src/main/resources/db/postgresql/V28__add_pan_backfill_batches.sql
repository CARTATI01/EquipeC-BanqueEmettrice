CREATE TABLE public.pan_backfill_batches (
    id UUID PRIMARY KEY,
    generation UUID NOT NULL,
    card_ids UUID[] NOT NULL CHECK (cardinality(card_ids) BETWEEN 1 AND 100),
    reserved_xid xid8 NOT NULL DEFAULT pg_current_xact_id(),
    completed_xid xid8,
    outcome TEXT CHECK (outcome IN ('COMPLETED', 'INCIDENT'))
);
CREATE UNIQUE INDEX uq_pan_backfill_open_batch ON public.pan_backfill_batches ((TRUE)) WHERE outcome IS NULL;
REVOKE ALL ON public.pan_backfill_batches FROM PUBLIC, issuer_core_app;

CREATE FUNCTION public.guard_pan_open_batch()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF TG_TABLE_NAME = 'pan_crypto_policy' THEN
        IF EXISTS (SELECT 1 FROM public.pan_backfill_batches WHERE outcome IS NULL) THEN
            RAISE EXCEPTION 'PAN backfill batch still open' USING ERRCODE = '55000';
        END IF;
    ELSIF NEW.issuance_open AND EXISTS (SELECT 1 FROM public.pan_backfill_batches WHERE outcome IS NULL) THEN
        RAISE EXCEPTION 'PAN backfill batch still open' USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION public.lock_pan_backfill_worker()
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF NOT pg_try_advisory_xact_lock(62428, 1) THEN
        RAISE EXCEPTION 'PAN backfill worker busy' USING ERRCODE = '55P03';
    END IF;
END;
$$;

CREATE FUNCTION public.require_pan_backfill_phase(expected UUID)
RETURNS uuid
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    target UUID;
BEGIN
    target := public.pan_lock_backfill(expected);
    IF NOT EXISTS (SELECT 1 FROM public.pan_rotation_state WHERE singleton AND NOT issuance_open) THEN
        RAISE EXCEPTION 'PAN backfill requires suspended issuance' USING ERRCODE = '55000';
    END IF;
    RETURN target;
END;
$$;

CREATE FUNCTION public.pan_reserve_backfill_batch(expected UUID, requested UUID, batch_size INTEGER)
RETURNS uuid
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    target UUID;
    active_batch UUID;
    pending UUID[];
BEGIN
    PERFORM public.lock_pan_backfill_worker();
    target := public.require_pan_backfill_phase(expected);
    IF requested IS NULL OR batch_size IS NULL OR batch_size NOT BETWEEN 1 AND 100 THEN
        RAISE EXCEPTION 'Invalid PAN backfill reservation' USING ERRCODE = '22023';
    END IF;
    SELECT b.id INTO active_batch FROM public.pan_backfill_batches b
        WHERE b.generation = expected AND b.outcome IS NULL;
    IF active_batch IS NOT NULL THEN
        RETURN active_batch;
    END IF;
    SELECT array_agg(candidate.card_id ORDER BY candidate.card_id) INTO pending
    FROM (
        SELECT p.card_id FROM public.card_pan_protections p
        WHERE NOT EXISTS (SELECT 1 FROM public.card_pan_fingerprints f
            WHERE f.card_id = p.card_id AND f.hmac_key_version = target::text)
        ORDER BY p.card_id LIMIT batch_size FOR UPDATE OF p SKIP LOCKED
    ) candidate;
    IF pending IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO public.pan_backfill_batches (id, generation, card_ids) VALUES (requested, expected, pending);
    RETURN requested;
END;
$$;

CREATE FUNCTION public.require_pan_backfill_batch(expected UUID, batch UUID)
RETURNS uuid[]
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    reserved UUID[];
BEGIN
    SELECT b.card_ids INTO reserved FROM public.pan_backfill_batches b
        WHERE b.id = batch AND b.generation = expected AND b.outcome IS NULL
          AND b.reserved_xid <> pg_current_xact_id() FOR UPDATE;
    IF reserved IS NULL THEN
        RAISE EXCEPTION 'PAN backfill batch unavailable' USING ERRCODE = '55000';
    END IF;
    RETURN reserved;
END;
$$;

CREATE FUNCTION public.pan_load_backfill_batch(expected UUID, batch UUID)
RETURNS TABLE (card_id UUID, format_version INTEGER, aes_key_id TEXT, nonce BYTEA, ciphertext_and_tag BYTEA,
    primary_version UUID, primary_fingerprint BYTEA, secondary_version UUID)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    target UUID;
    reserved UUID[];
    loaded INTEGER;
BEGIN
    PERFORM public.lock_pan_backfill_worker();
    target := public.require_pan_backfill_phase(expected);
    reserved := public.require_pan_backfill_batch(expected, batch);
    RETURN QUERY SELECT p.card_id, p.format_version, p.aes_key_id, p.nonce, p.ciphertext_and_tag,
        policy.hmac_primary_id, f.fingerprint, target
    FROM public.card_pan_protections p
    CROSS JOIN public.pan_crypto_policy policy
    LEFT JOIN public.card_pan_fingerprints f ON f.card_id = p.card_id
        AND f.hmac_key_version = policy.hmac_primary_id::text
    WHERE policy.singleton AND p.card_id = ANY(reserved)
    ORDER BY p.card_id FOR UPDATE OF p SKIP LOCKED;
    GET DIAGNOSTICS loaded = ROW_COUNT;
    IF loaded <> cardinality(reserved) THEN
        RAISE EXCEPTION 'PAN backfill protections unavailable' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.guard_pan_fingerprint_v28()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    policy_owner NAME;
BEGIN
    SELECT pg_get_userbyid(c.relowner) INTO policy_owner
        FROM pg_class c WHERE c.oid = 'public.pan_backfill_batches'::regclass;
    -- The maintenance owner is reached by the scoped SECURITY DEFINER writer below.
    IF current_user <> policy_owner THEN
        PERFORM public.require_open_pan_issuance(NULL);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.lock_pan_crypto_policy() p
                   WHERE NEW.hmac_key_version IN (p.hmac_primary_id::text, p.hmac_secondary_id::text)) THEN
        RAISE EXCEPTION 'PAN HMAC version not active' USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION public.pan_insert_backfill_alias(expected UUID, batch UUID, card UUID, alias_id UUID, digest BYTEA)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    target UUID;
    reserved UUID[];
BEGIN
    PERFORM public.lock_pan_backfill_worker();
    target := public.require_pan_backfill_phase(expected);
    reserved := public.require_pan_backfill_batch(expected, batch);
    IF card IS NULL OR NOT (card = ANY(reserved)) OR digest IS NULL OR octet_length(digest) <> 32 THEN
        RAISE EXCEPTION 'Invalid PAN backfill alias' USING ERRCODE = '55000';
    END IF;
    INSERT INTO public.card_pan_fingerprints (id, card_id, hmac_key_version, fingerprint)
        VALUES (alias_id, card, target::text, digest) ON CONFLICT DO NOTHING;
    IF NOT EXISTS (SELECT 1 FROM public.card_pan_fingerprints f
        WHERE f.card_id = card AND f.hmac_key_version = target::text AND f.fingerprint = digest) THEN
        RAISE EXCEPTION 'PAN backfill alias conflict' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.pan_complete_backfill_batch(expected UUID, batch UUID)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    target UUID;
    reserved UUID[];
BEGIN
    PERFORM public.lock_pan_backfill_worker();
    target := public.require_pan_backfill_phase(expected);
    reserved := public.require_pan_backfill_batch(expected, batch);
    IF EXISTS (SELECT 1 FROM unnest(reserved) AS member(card)
               WHERE NOT EXISTS (SELECT 1 FROM public.card_pan_fingerprints f
                   WHERE f.card_id = member.card AND f.hmac_key_version = target::text)) THEN
        RAISE EXCEPTION 'PAN backfill batch incomplete' USING ERRCODE = '55000';
    END IF;
    UPDATE public.pan_backfill_batches SET outcome = 'COMPLETED', completed_xid = pg_current_xact_id() WHERE id = batch;
END;
$$;

CREATE FUNCTION public.pan_fail_backfill_batch(expected UUID, batch UUID)
RETURNS void
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.lock_pan_backfill_worker();
    PERFORM public.lock_pan_transition(expected);
    PERFORM public.require_pan_backfill_batch(expected, batch);
    PERFORM public.pan_report_rotation_incident(expected, batch);
    UPDATE public.pan_backfill_batches SET outcome = 'INCIDENT' WHERE id = batch;
END;
$$;

CREATE TRIGGER guard_pan_batch_policy BEFORE UPDATE ON public.pan_crypto_policy
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_open_batch();
CREATE TRIGGER guard_pan_batch_issuance BEFORE UPDATE ON public.pan_rotation_state
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_open_batch();

DROP TRIGGER guard_pan_fingerprint_insert ON public.card_pan_fingerprints;
CREATE TRIGGER guard_pan_fingerprint_insert BEFORE INSERT ON public.card_pan_fingerprints
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_fingerprint_v28();

CREATE FUNCTION public.require_pan_batch_alias_commit()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.pan_rotation_state WHERE singleton AND NOT issuance_open)
        AND NOT EXISTS (
            SELECT 1 FROM public.pan_backfill_batches b
            JOIN public.pan_crypto_policy p ON p.generation = b.generation AND p.singleton
            WHERE b.outcome = 'COMPLETED' AND b.completed_xid = pg_current_xact_id()
                AND NEW.card_id = ANY(b.card_ids) AND NEW.hmac_key_version = p.hmac_secondary_id::text
        ) THEN
        RAISE EXCEPTION 'PAN backfill alias requires batch completion' USING ERRCODE = '55000';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER require_pan_batch_alias_commit
AFTER INSERT ON public.card_pan_fingerprints DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION public.require_pan_batch_alias_commit();
REVOKE ALL ON FUNCTION public.require_pan_batch_alias_commit() FROM PUBLIC, issuer_core_app;

-- Grant only the five worker entry points via the DBA provisioning procedure.
REVOKE ALL ON FUNCTION public.guard_pan_open_batch() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.lock_pan_backfill_worker() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.require_pan_backfill_phase(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_reserve_backfill_batch(UUID, UUID, INTEGER) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.require_pan_backfill_batch(UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_load_backfill_batch(UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.guard_pan_fingerprint_v28() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_insert_backfill_alias(UUID, UUID, UUID, UUID, BYTEA) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_complete_backfill_batch(UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_fail_backfill_batch(UUID, UUID) FROM PUBLIC, issuer_core_app;
