CREATE TABLE public.pan_rotation_state (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    issuance_open BOOLEAN NOT NULL DEFAULT FALSE,
    blocking_incident UUID,
    incident_at TIMESTAMPTZ,
    CHECK ((blocking_incident IS NULL) = (incident_at IS NULL))
);

INSERT INTO public.pan_rotation_state (singleton) VALUES (TRUE);
REVOKE ALL ON public.pan_rotation_state FROM PUBLIC, issuer_core_app;

CREATE FUNCTION public.pan_coverage_missing(target_version UUID)
RETURNS BOOLEAN
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT EXISTS (
        SELECT 1 FROM public.cards c
        WHERE NOT EXISTS (
            SELECT 1 FROM public.card_pan_protections p WHERE p.card_id = c.id
        ) OR NOT EXISTS (
            SELECT 1 FROM public.card_pan_fingerprints f
            WHERE f.card_id = c.id AND f.hmac_key_version = target_version::text
        )
    );
$$;

CREATE FUNCTION public.require_open_pan_issuance(expected UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    actual UUID;
BEGIN
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'PAN issuance requires read committed' USING ERRCODE = '55000';
    END IF;
    SELECT generation INTO actual FROM public.pan_crypto_policy WHERE singleton FOR SHARE;
    IF actual IS NULL OR (expected IS NOT NULL AND actual <> expected)
       OR NOT COALESCE((SELECT issuance_open FROM public.pan_rotation_state WHERE singleton), FALSE) THEN
        RAISE EXCEPTION 'PAN issuance unavailable' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.lock_pan_transition(expected UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    actual UUID;
BEGIN
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'PAN transition requires read committed' USING ERRCODE = '55000';
    END IF;
    SELECT generation INTO actual FROM public.pan_crypto_policy WHERE singleton FOR UPDATE;
    IF expected IS NULL OR actual IS DISTINCT FROM expected THEN
        RAISE EXCEPTION 'PAN policy generation mismatch' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.pan_set_issuance(expected UUID, allow_issuance BOOLEAN)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.lock_pan_transition(expected);
    IF allow_issuance IS NULL OR (allow_issuance AND EXISTS (
        SELECT 1 FROM public.pan_rotation_state WHERE singleton AND blocking_incident IS NOT NULL
    )) THEN
        RAISE EXCEPTION 'PAN issuance cannot be reopened' USING ERRCODE = '55000';
    END IF;
    IF allow_issuance AND EXISTS (
        SELECT 1 FROM public.pan_crypto_policy p WHERE p.singleton AND public.pan_coverage_missing(p.hmac_primary_id)
    ) THEN
        RAISE EXCEPTION 'PAN coverage incomplete' USING ERRCODE = '55000';
    END IF;
    UPDATE public.pan_rotation_state SET issuance_open = allow_issuance WHERE singleton;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'PAN rotation state unavailable' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.pan_transition_hmac(expected UUID, next_generation UUID, target_primary UUID, target_secondary UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.lock_pan_transition(expected);
    UPDATE public.pan_crypto_policy
        SET generation = next_generation, hmac_primary_id = target_primary, hmac_secondary_id = target_secondary
        WHERE singleton;
END;
$$;

CREATE FUNCTION public.pan_report_rotation_incident(expected UUID, incident UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.lock_pan_transition(expected);
    IF incident IS NULL OR NOT EXISTS (SELECT 1 FROM public.pan_crypto_policy
            WHERE singleton AND hmac_secondary_id IS NOT NULL) THEN
        RAISE EXCEPTION 'PAN incident cannot be recorded' USING ERRCODE = '55000';
    END IF;
    UPDATE public.pan_rotation_state SET issuance_open = FALSE,
           blocking_incident = COALESCE(blocking_incident, incident),
           incident_at = COALESCE(incident_at, clock_timestamp())
    WHERE singleton;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'PAN rotation state unavailable' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.pan_lock_backfill(expected UUID)
RETURNS UUID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    actual UUID;
    target UUID;
BEGIN
    SELECT generation, hmac_secondary_id INTO actual, target
        FROM public.pan_crypto_policy WHERE singleton FOR SHARE;
    IF current_setting('transaction_isolation') <> 'read committed'
        OR expected IS NULL OR actual IS DISTINCT FROM expected OR target IS NULL
        OR NOT EXISTS (SELECT 1 FROM public.pan_rotation_state WHERE singleton AND blocking_incident IS NULL) THEN
        RAISE EXCEPTION 'PAN backfill unavailable' USING ERRCODE = '55000';
    END IF;
    RETURN target;
END;
$$;

CREATE FUNCTION public.pan_clear_rotation_incident(expected UUID, incident UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.lock_pan_transition(expected);
    UPDATE public.pan_rotation_state SET blocking_incident = NULL, incident_at = NULL
        WHERE singleton AND NOT issuance_open AND blocking_incident = incident;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'PAN incident acknowledgement refused' USING ERRCODE = '55000';
    END IF;
END;
$$;

CREATE FUNCTION public.guard_pan_policy_transition()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF TG_OP = 'DELETE' OR TG_OP = 'TRUNCATE' THEN
        RAISE EXCEPTION 'PAN policy cannot be removed' USING ERRCODE = '55000';
    END IF;
    IF current_setting('transaction_isolation') <> 'read committed' OR NOT EXISTS (
        SELECT 1 FROM public.pan_rotation_state WHERE singleton AND NOT issuance_open AND blocking_incident IS NULL
    ) THEN
        RAISE EXCEPTION 'PAN policy transition unavailable' USING ERRCODE = '55000';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.pan_key_bindings a JOIN public.pan_key_bindings h ON a.environment = h.environment
        WHERE a.key_id = NEW.aes_key_id AND a.key_usage = 'aes'
          AND h.key_id = NEW.hmac_primary_id AND h.key_usage = 'hmac'
          AND (NEW.hmac_secondary_id IS NULL OR EXISTS (
              SELECT 1 FROM public.pan_key_bindings s WHERE s.key_id = NEW.hmac_secondary_id
              AND s.key_usage = 'hmac' AND s.environment = a.environment
          ))
    ) THEN
        RAISE EXCEPTION 'PAN key binding unavailable' USING ERRCODE = '55000';
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.hmac_secondary_id IS NOT NULL OR public.pan_coverage_missing(NEW.hmac_primary_id) THEN
            RAISE EXCEPTION 'PAN initial coverage incomplete' USING ERRCODE = '55000';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.hmac_primary_id IS NOT DISTINCT FROM OLD.hmac_primary_id
       AND NEW.hmac_secondary_id IS NOT DISTINCT FROM OLD.hmac_secondary_id THEN
        -- Preserve the anchor-generation refresh and emergency AES replacement paths.
        IF public.pan_coverage_missing(NEW.hmac_primary_id) THEN
            RAISE EXCEPTION 'PAN coverage incomplete' USING ERRCODE = '55000';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.aes_key_id IS DISTINCT FROM OLD.aes_key_id OR (
        OLD.hmac_secondary_id IS NULL AND
            (NEW.hmac_primary_id IS DISTINCT FROM OLD.hmac_primary_id OR NEW.hmac_secondary_id IS NULL)
    ) OR (
        OLD.hmac_secondary_id IS NOT NULL AND
            (NEW.hmac_secondary_id IS NOT NULL OR
             NEW.hmac_primary_id NOT IN (OLD.hmac_primary_id, OLD.hmac_secondary_id))
    ) THEN
        RAISE EXCEPTION 'PAN HMAC transition not allowed' USING ERRCODE = '55000';
    END IF;
    IF public.pan_coverage_missing(NEW.hmac_primary_id) THEN
        RAISE EXCEPTION 'PAN coverage incomplete' USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION public.guard_pan_insert()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    PERFORM public.require_open_pan_issuance(NULL);
    IF TG_TABLE_NAME = 'card_pan_protections' THEN
        IF NOT EXISTS (SELECT 1 FROM public.pan_crypto_policy
                WHERE singleton AND aes_key_id::text = NEW.aes_key_id) THEN
            RAISE EXCEPTION 'PAN AES version not active' USING ERRCODE = '55000';
        END IF;
    ELSIF TG_TABLE_NAME = 'card_pan_fingerprints' THEN
        IF NOT EXISTS (SELECT 1 FROM public.pan_crypto_policy
                WHERE singleton AND NEW.hmac_key_version IN (hmac_primary_id::text, hmac_secondary_id::text)) THEN
            RAISE EXCEPTION 'PAN HMAC version not active' USING ERRCODE = '55000';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION public.require_card_pan_coverage()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.card_pan_protections WHERE card_id = NEW.id)
        OR EXISTS (
            SELECT 1 FROM public.pan_crypto_policy p
            CROSS JOIN LATERAL (VALUES (p.hmac_primary_id), (p.hmac_secondary_id)) active(version)
            WHERE p.singleton AND active.version IS NOT NULL AND NOT EXISTS (
                SELECT 1 FROM public.card_pan_fingerprints f WHERE f.card_id = NEW.id
                    AND f.hmac_key_version = active.version::text
            )
        ) THEN
        RAISE EXCEPTION 'Card PAN coverage incomplete' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER guard_pan_policy_transition BEFORE INSERT OR UPDATE OR DELETE ON public.pan_crypto_policy
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_policy_transition();
CREATE TRIGGER guard_pan_policy_truncate BEFORE TRUNCATE ON public.pan_crypto_policy
FOR EACH STATEMENT EXECUTE FUNCTION public.guard_pan_policy_transition();

CREATE TRIGGER guard_card_pan_insert BEFORE INSERT ON public.cards
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_insert();
CREATE TRIGGER guard_pan_protection_insert BEFORE INSERT ON public.card_pan_protections
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_insert();
CREATE TRIGGER guard_pan_fingerprint_insert BEFORE INSERT ON public.card_pan_fingerprints
FOR EACH ROW EXECUTE FUNCTION public.guard_pan_insert();

CREATE CONSTRAINT TRIGGER require_card_pan_coverage AFTER INSERT ON public.cards
DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION public.require_card_pan_coverage();

-- Explicit DBA grants to distinct NOLOGIN groups after migration:
-- transition: pan_set_issuance, pan_transition_hmac, pan_clear_rotation_incident
-- worker: pan_lock_backfill, pan_report_rotation_incident
REVOKE ALL ON FUNCTION public.pan_coverage_missing(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.require_open_pan_issuance(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.lock_pan_transition(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_set_issuance(UUID, BOOLEAN) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_transition_hmac(UUID, UUID, UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_report_rotation_incident(UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_lock_backfill(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.pan_clear_rotation_incident(UUID, UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.guard_pan_policy_transition() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.guard_pan_insert() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.require_card_pan_coverage() FROM PUBLIC, issuer_core_app;
GRANT EXECUTE ON FUNCTION public.require_open_pan_issuance(UUID) TO issuer_core_app;
