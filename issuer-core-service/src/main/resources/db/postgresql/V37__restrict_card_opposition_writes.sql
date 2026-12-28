REVOKE ALL ON public.card_oppositions FROM PUBLIC, issuer_core_app;
GRANT INSERT ON public.card_oppositions TO issuer_core_app;
GRANT UPDATE (status, version) ON public.cards TO issuer_core_app;

CREATE FUNCTION public.guard_card_opposition_status()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF current_user = 'issuer_core_app'
       AND (OLD.status <> 'ACTIVE' OR NEW.status <> 'BLOCKED' OR NEW.version <> OLD.version + 1) THEN
        RAISE EXCEPTION 'Card status update rejected' USING ERRCODE = '23514';
    END IF;
    IF NEW.status = 'ACTIVE' AND OLD.status <> 'ACTIVE' THEN
        IF OLD.status = 'BLOCKED' OR EXISTS (SELECT 1 FROM public.card_oppositions WHERE card_id = OLD.id) THEN
            RAISE EXCEPTION 'Card reactivation rejected' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER guard_card_opposition_status
BEFORE UPDATE OF status, version ON public.cards
FOR EACH ROW EXECUTE FUNCTION public.guard_card_opposition_status();
