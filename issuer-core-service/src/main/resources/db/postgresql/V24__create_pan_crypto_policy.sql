CREATE SEQUENCE public.pan_nonce_counter AS BIGINT START WITH 1 MINVALUE 1 NO CYCLE CACHE 1;

CREATE TABLE public.pan_crypto_policy (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    generation UUID NOT NULL,
    aes_key_id UUID NOT NULL,
    hmac_primary_id UUID NOT NULL,
    hmac_secondary_id UUID,
    CHECK (aes_key_id <> hmac_primary_id),
    CHECK (hmac_secondary_id IS NULL OR
           (hmac_secondary_id <> hmac_primary_id AND hmac_secondary_id <> aes_key_id))
);

CREATE TABLE public.pan_crypto_generations (
    generation UUID PRIMARY KEY
);

CREATE TABLE public.pan_aes_key_versions (
    aes_key_id UUID PRIMARY KEY
);

CREATE FUNCTION public.register_pan_crypto_generation()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    INSERT INTO public.pan_crypto_generations VALUES (NEW.generation);
    IF TG_OP = 'INSERT' OR OLD.aes_key_id IS DISTINCT FROM NEW.aes_key_id THEN
        INSERT INTO public.pan_aes_key_versions VALUES (NEW.aes_key_id);
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER register_pan_crypto_generation
BEFORE INSERT OR UPDATE ON public.pan_crypto_policy
FOR EACH ROW EXECUTE FUNCTION public.register_pan_crypto_generation();

-- No row is provisioned by Flyway. Provisioning the first generation is an operator action.
CREATE FUNCTION public.lock_pan_crypto_policy()
RETURNS TABLE (generation UUID, aes_key_id UUID, hmac_primary_id UUID, hmac_secondary_id UUID)
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT p.generation, p.aes_key_id, p.hmac_primary_id, p.hmac_secondary_id
    FROM public.pan_crypto_policy p WHERE p.singleton FOR SHARE;
$$;

REVOKE ALL ON TABLE public.pan_crypto_policy, public.pan_crypto_generations, public.pan_aes_key_versions
    FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.register_pan_crypto_generation() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON SEQUENCE public.pan_nonce_counter FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.lock_pan_crypto_policy() FROM PUBLIC, issuer_core_app;
GRANT USAGE ON SEQUENCE public.pan_nonce_counter TO issuer_core_app;
GRANT EXECUTE ON FUNCTION public.lock_pan_crypto_policy() TO issuer_core_app;
