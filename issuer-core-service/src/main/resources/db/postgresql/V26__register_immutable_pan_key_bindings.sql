CREATE TABLE public.pan_key_bindings (
    key_id UUID PRIMARY KEY,
    environment TEXT NOT NULL CHECK (environment ~ '^[a-z][a-z0-9-]{0,31}$'),
    key_usage TEXT NOT NULL CHECK (key_usage IN ('aes', 'hmac')),
    control_value BYTEA NOT NULL CHECK (pg_catalog.octet_length(control_value) = 32)
);

CREATE FUNCTION public.reject_pan_key_binding_mutation()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    RAISE EXCEPTION 'PAN key bindings are append-only';
END;
$$;

CREATE TRIGGER reject_pan_key_binding_mutation
BEFORE UPDATE OR DELETE OR TRUNCATE ON public.pan_key_bindings
FOR EACH STATEMENT EXECUTE FUNCTION public.reject_pan_key_binding_mutation();

CREATE FUNCTION public.matches_pan_key_binding(UUID, TEXT, TEXT, BYTEA)
RETURNS BOOLEAN
LANGUAGE sql
STABLE
STRICT
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    SELECT EXISTS (
        SELECT 1 FROM public.pan_key_bindings b
        WHERE b.key_id = $1 AND b.environment = $2 AND b.key_usage = $3 AND b.control_value = $4
    );
$$;

REVOKE ALL ON TABLE public.pan_key_bindings FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.reject_pan_key_binding_mutation() FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.matches_pan_key_binding(UUID, TEXT, TEXT, BYTEA) FROM PUBLIC, issuer_core_app;
GRANT EXECUTE ON FUNCTION public.matches_pan_key_binding(UUID, TEXT, TEXT, BYTEA) TO issuer_core_app;
-- A DBA grants only INSERT on the table to the independently provisioned operator role.
