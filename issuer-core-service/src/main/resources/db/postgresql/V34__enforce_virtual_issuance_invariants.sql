ALTER TABLE public.cards ADD CONSTRAINT fk_cards_virtual_account_holder
    FOREIGN KEY (account_id, holder_id) REFERENCES public.funding_sources (id, holder_id);

ALTER TABLE public.cards ADD CONSTRAINT ck_cards_virtual_max_validity
    CHECK (card_type <> 'VIRTUAL' OR expires_at <= issued_at + INTERVAL '24 hours');
