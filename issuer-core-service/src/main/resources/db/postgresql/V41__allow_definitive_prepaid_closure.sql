CREATE OR REPLACE FUNCTION public.guard_card_opposition_status()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF OLD.status = 'CLOSED' AND NEW.status <> 'CLOSED' THEN
        IF current_user = 'issuer_core_app' THEN
            RAISE EXCEPTION 'Card closure is irreversible' USING ERRCODE = '23514';
        END IF;
        IF EXISTS (SELECT 1 FROM public.card_closures WHERE card_id = OLD.id) THEN
            RAISE EXCEPTION 'Card closure is irreversible' USING ERRCODE = '23514';
        END IF;
    END IF;
    IF current_user = 'issuer_core_app' AND (
        NEW.version <> OLD.version + 1 OR NOT (
            (OLD.status = 'ACTIVE' AND NEW.status = 'BLOCKED')
            OR (OLD.status IN ('ACTIVE', 'BLOCKED', 'EXPIRED') AND NEW.status = 'CLOSED')
        )
    ) THEN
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

CREATE FUNCTION public.guard_prepaid_balance_closure()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF OLD.status = 'CLOSED' AND NEW.status <> 'CLOSED'
       AND EXISTS (SELECT 1 FROM public.prepaid_balances WHERE id = OLD.id) THEN
        RAISE EXCEPTION 'Prepaid balance closure is irreversible' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER guard_prepaid_balance_closure
BEFORE UPDATE OF status ON public.funding_sources
FOR EACH ROW EXECUTE FUNCTION public.guard_prepaid_balance_closure();
