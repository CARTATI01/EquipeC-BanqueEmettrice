REVOKE ALL ON card_reveal_requests, card_reveal_attempts FROM PUBLIC, issuer_core_app;
GRANT SELECT, INSERT ON card_reveal_requests, card_reveal_attempts TO issuer_core_app;
GRANT UPDATE (consumed_at) ON card_reveal_requests TO issuer_core_app;

CREATE FUNCTION public.guard_card_reveal_consumption()
RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.consumed_at IS NOT NULL THEN
            RAISE EXCEPTION 'Invalid reveal request' USING ERRCODE = '23514';
        END IF;
    ELSIF OLD.consumed_at IS NOT NULL OR NEW.consumed_at IS NULL
        OR NEW.expires_at <= statement_timestamp() THEN
        RAISE EXCEPTION 'Invalid reveal consumption' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER guard_card_reveal_consumption
BEFORE INSERT OR UPDATE ON public.card_reveal_requests
FOR EACH ROW EXECUTE FUNCTION public.guard_card_reveal_consumption();

CREATE FUNCTION public.read_reveal_pan(p_request UUID, p_client UUID)
RETURNS TABLE (format_version integer, aes_key_id text, nonce bytea, ciphertext_and_tag bytea)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
    SELECT p.format_version, p.aes_key_id, p.nonce, p.ciphertext_and_tag
    FROM public.card_reveal_requests r
    JOIN public.cards c ON c.id = r.card_id AND c.holder_id = r.client_id
    JOIN public.funding_sources f ON f.id = COALESCE(c.account_id, c.prepaid_balance_id)
    JOIN public.card_pan_protections p ON p.card_id = c.id
    WHERE r.id = p_request AND r.client_id = p_client
      AND r.consumed_at IS NOT NULL AND r.expires_at > statement_timestamp()
      AND r.xmin = pg_current_xact_id()::xid
      AND c.status = 'ACTIVE' AND f.status = 'ACTIVE'
$$;
REVOKE ALL ON FUNCTION public.read_reveal_pan(UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.read_reveal_pan(UUID, UUID) TO issuer_core_app;
