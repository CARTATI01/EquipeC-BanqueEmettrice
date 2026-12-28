ALTER TABLE public.pan_key_bindings DROP CONSTRAINT pan_key_bindings_key_usage_check;
ALTER TABLE public.pan_key_bindings ADD CONSTRAINT pan_key_bindings_key_usage_check
    CHECK (key_usage IN ('aes', 'hmac', 'cvv'));

CREATE TABLE public.card_cvv_policy (
    singleton BOOLEAN PRIMARY KEY CHECK (singleton),
    key_id UUID NOT NULL REFERENCES public.pan_key_bindings(key_id)
);

CREATE TABLE public.card_cvv_versions (
    card_id UUID PRIMARY KEY REFERENCES public.cards(id),
    key_id UUID NOT NULL REFERENCES public.pan_key_bindings(key_id)
);

CREATE TRIGGER reject_card_cvv_version_mutation
BEFORE UPDATE OR DELETE OR TRUNCATE ON public.card_cvv_versions
FOR EACH STATEMENT EXECUTE FUNCTION public.reject_pan_key_binding_mutation();

CREATE FUNCTION public.bind_card_cvv_version(UUID, TEXT)
RETURNS UUID
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
    INSERT INTO public.card_cvv_versions (card_id, key_id)
    SELECT $1, active.key_id
    FROM public.card_cvv_policy active
    JOIN public.pan_key_bindings binding ON binding.key_id = active.key_id
    WHERE active.singleton AND binding.key_usage = 'cvv' AND binding.environment = $2
    FOR SHARE OF active
    RETURNING key_id;
$$;

REVOKE ALL ON public.card_cvv_policy, public.card_cvv_versions FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.bind_card_cvv_version(UUID, TEXT) FROM PUBLIC, issuer_core_app;
GRANT SELECT ON public.card_cvv_versions TO issuer_core_app;
GRANT EXECUTE ON FUNCTION public.bind_card_cvv_version(UUID, TEXT) TO issuer_core_app;
