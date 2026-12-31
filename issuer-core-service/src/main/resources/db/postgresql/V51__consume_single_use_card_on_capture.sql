-- Preserve V41 opposition and closure checks. A single-use card can only be
-- consumed with a matching settled reservation and immutable capture debit.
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
            OR (OLD.status = 'ACTIVE' AND NEW.status = 'USED'
                AND OLD.card_type = 'VIRTUAL' AND OLD.single_use IS TRUE
                AND EXISTS (
                    SELECT 1 FROM public.payment_transactions p
                    JOIN public.fund_reservations r ON r.payment_transaction_id = p.id
                    JOIN public.ledger_entries l ON l.id = p.capture_ledger_entry_id
                    WHERE p.card_id = OLD.id AND p.funding_source_id = OLD.account_id
                      AND p.status = 'CAPTUREE' AND r.status = 'CAPTURED'
                      AND l.entry_type = 'CAPTURE' AND l.direction = 'DEBIT'
                      AND l.transaction_id = p.transaction_id AND l.amount = p.amount
                      AND l.funding_source_id = p.funding_source_id AND l.currency = p.currency
                ))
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

-- Hibernate can flush payment and reservation in either order. Apply the
-- transition at commit, while the transaction still holds the source lock.
CREATE FUNCTION public.consume_single_use_card_on_capture()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM public.cards
               WHERE id = NEW.card_id AND card_type = 'VIRTUAL' AND single_use IS TRUE) THEN
        UPDATE public.cards SET status = 'USED', version = version + 1
        WHERE id = NEW.card_id AND status = 'ACTIVE';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Single-use card cannot be consumed' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER consume_single_use_card_on_capture
AFTER UPDATE ON public.payment_transactions
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW WHEN (OLD.status = 'AUTORISEE' AND NEW.status = 'CAPTUREE')
EXECUTE FUNCTION public.consume_single_use_card_on_capture();
