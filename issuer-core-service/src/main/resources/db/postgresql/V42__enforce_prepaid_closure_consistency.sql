CREATE FUNCTION public.assert_prepaid_closure_consistency(balance_id UUID)
RETURNS void
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM public.cards c
        JOIN public.funding_sources f ON f.id = c.prepaid_balance_id
        LEFT JOIN public.card_closures t ON t.card_id = c.id
        WHERE c.prepaid_balance_id = balance_id
          AND c.card_type = 'PREPAID'
          AND ((c.status = 'CLOSED') <> (f.status = 'CLOSED')
            OR (c.status = 'CLOSED') <> (t.card_id IS NOT NULL))
    ) THEN
        RAISE EXCEPTION 'Inconsistent prepaid closure' USING ERRCODE = '23514',
            CONSTRAINT = 'ck_prepaid_closure_consistency';
    END IF;
END;
$$;

CREATE FUNCTION public.check_prepaid_closure_consistency()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF TG_TABLE_NAME = 'cards' THEN
        PERFORM public.assert_prepaid_closure_consistency(NEW.prepaid_balance_id);
        IF TG_OP = 'UPDATE' AND OLD.prepaid_balance_id IS DISTINCT FROM NEW.prepaid_balance_id THEN
            PERFORM public.assert_prepaid_closure_consistency(OLD.prepaid_balance_id);
        END IF;
    ELSIF TG_TABLE_NAME = 'funding_sources' THEN
        PERFORM public.assert_prepaid_closure_consistency(NEW.id);
    ELSE
        IF TG_OP <> 'INSERT' THEN
            PERFORM public.assert_prepaid_closure_consistency(
                (SELECT prepaid_balance_id FROM public.cards WHERE id = OLD.card_id));
        END IF;
        IF TG_OP <> 'DELETE' THEN
            PERFORM public.assert_prepaid_closure_consistency(
                (SELECT prepaid_balance_id FROM public.cards WHERE id = NEW.card_id));
        END IF;
    END IF;
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public.assert_prepaid_closure_consistency(UUID) FROM PUBLIC, issuer_core_app;
REVOKE ALL ON FUNCTION public.check_prepaid_closure_consistency() FROM PUBLIC, issuer_core_app;

CREATE CONSTRAINT TRIGGER ck_prepaid_card_closure
AFTER INSERT OR UPDATE OF status, prepaid_balance_id ON public.cards
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (NEW.prepaid_balance_id IS NOT NULL)
EXECUTE FUNCTION public.check_prepaid_closure_consistency();

CREATE CONSTRAINT TRIGGER ck_prepaid_balance_closure
AFTER UPDATE OF status ON public.funding_sources
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status AND (OLD.status = 'CLOSED' OR NEW.status = 'CLOSED'))
EXECUTE FUNCTION public.check_prepaid_closure_consistency();

CREATE CONSTRAINT TRIGGER ck_prepaid_closure_trace
AFTER INSERT OR DELETE OR UPDATE OF card_id ON public.card_closures
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION public.check_prepaid_closure_consistency();

-- Validate installed data after the trigger DDL has acquired its table locks.
DO $$
BEGIN
    PERFORM public.assert_prepaid_closure_consistency(c.prepaid_balance_id)
    FROM public.cards c
    LEFT JOIN public.card_closures t ON t.card_id = c.id
    JOIN public.funding_sources f ON f.id = c.prepaid_balance_id
    WHERE c.card_type = 'PREPAID'
      AND (c.status = 'CLOSED' OR f.status = 'CLOSED' OR t.card_id IS NOT NULL);
END;
$$;
