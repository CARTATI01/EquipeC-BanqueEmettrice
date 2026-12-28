CREATE UNIQUE INDEX uk_cards_open_prepaid_holder
    ON public.cards (holder_id)
    WHERE card_type = 'PREPAID' AND status <> 'CLOSED';

ALTER TABLE public.funding_sources ADD CONSTRAINT uk_funding_source_id_holder UNIQUE (id, holder_id);

ALTER TABLE public.cards ADD CONSTRAINT fk_cards_prepaid_holder
    FOREIGN KEY (prepaid_balance_id, holder_id) REFERENCES public.funding_sources (id, holder_id);
