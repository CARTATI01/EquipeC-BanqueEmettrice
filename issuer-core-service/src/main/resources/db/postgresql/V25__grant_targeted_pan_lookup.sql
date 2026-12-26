CREATE FUNCTION public.find_card_id_by_pan_fingerprint(key_version UUID, digest BYTEA)
RETURNS UUID
LANGUAGE sql
STABLE
STRICT
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT f.card_id
    FROM public.card_pan_fingerprints f
    WHERE f.hmac_key_version = key_version::text
      AND f.fingerprint = digest
      AND pg_catalog.octet_length(digest) = 32
      AND EXISTS (
          SELECT 1 FROM public.pan_crypto_policy p
          WHERE p.singleton AND key_version IN (p.hmac_primary_id, p.hmac_secondary_id)
      );
$$;

-- The Flyway migration role owns the function and the underlying tables.
REVOKE ALL ON FUNCTION public.find_card_id_by_pan_fingerprint(UUID, BYTEA) FROM PUBLIC, issuer_core_app;
GRANT EXECUTE ON FUNCTION public.find_card_id_by_pan_fingerprint(UUID, BYTEA) TO issuer_core_app;
