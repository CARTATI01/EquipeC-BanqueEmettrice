CREATE TABLE card_limit_policies (
    id UUID PRIMARY KEY,
    card_type VARCHAR(7) NOT NULL,
    identification_level VARCHAR(9),
    policy_scope VARCHAR(18) NOT NULL,
    revision INTEGER NOT NULL CHECK (revision > 0),
    daily_cents BIGINT NOT NULL CHECK (daily_cents >= 0),
    monthly_cents BIGINT NOT NULL CHECK (monthly_cents >= daily_cents),
    provision_max_cents BIGINT,
    virtual_budget_max_cents BIGINT,
    CONSTRAINT uk_card_limit_scope_revision UNIQUE (policy_scope, revision),
    CONSTRAINT uk_card_limit_id_scope UNIQUE (id, policy_scope),
    CONSTRAINT ck_card_limit_product CHECK (
        (card_type = 'CLASSIC' AND identification_level IS NULL AND policy_scope = 'CLASSIC'
            AND provision_max_cents IS NULL AND virtual_budget_max_cents IS NULL)
        OR (card_type = 'VIRTUAL' AND identification_level IS NULL AND policy_scope = 'VIRTUAL'
            AND provision_max_cents IS NULL AND virtual_budget_max_cents IS NOT NULL AND virtual_budget_max_cents > 0)
        OR (card_type = 'PREPAID' AND identification_level IS NOT NULL
            AND identification_level IN ('ANONYMOUS', 'VERIFIED')
            AND policy_scope = CONCAT('PREPAID_', identification_level)
            AND provision_max_cents IS NOT NULL AND provision_max_cents > 0 AND virtual_budget_max_cents IS NULL)
    )
);

CREATE TABLE prepaid_balances (
    id UUID PRIMARY KEY REFERENCES funding_sources (id)
);

CREATE TABLE cards (
    id UUID PRIMARY KEY,
    card_reference UUID NOT NULL,
    holder_id UUID NOT NULL,
    last4 VARCHAR(4) NOT NULL CHECK (REGEXP_LIKE(last4, '^[0-9]{4}$')),
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expiration_date DATE NOT NULL,
    card_type VARCHAR(7) NOT NULL,
    status VARCHAR(7) NOT NULL CHECK (status IN ('ACTIVE', 'BLOCKED', 'EXPIRED', 'USED', 'CLOSED')),
    policy_id UUID NOT NULL,
    policy_scope VARCHAR(18) NOT NULL,
    account_id UUID REFERENCES bank_accounts (id),
    prepaid_balance_id UUID REFERENCES prepaid_balances (id),
    identification_level VARCHAR(9),
    expires_at TIMESTAMP WITH TIME ZONE,
    max_amount_cents BIGINT,
    single_use BOOLEAN,
    allowed_merchant_id TEXT,
    version BIGINT NOT NULL,
    CONSTRAINT uk_cards_reference UNIQUE (card_reference),
    CONSTRAINT uk_cards_prepaid_balance UNIQUE (prepaid_balance_id),
    CONSTRAINT fk_cards_policy_scope FOREIGN KEY (policy_id, policy_scope)
        REFERENCES card_limit_policies (id, policy_scope),
    CONSTRAINT ck_cards_product CHECK (
        (card_type = 'CLASSIC' AND policy_scope = 'CLASSIC' AND account_id IS NOT NULL
            AND prepaid_balance_id IS NULL AND identification_level IS NULL
            AND expires_at IS NULL AND max_amount_cents IS NULL AND single_use IS NULL AND allowed_merchant_id IS NULL)
        OR (card_type = 'PREPAID' AND account_id IS NULL AND prepaid_balance_id IS NOT NULL
            AND identification_level IS NOT NULL AND identification_level IN ('ANONYMOUS', 'VERIFIED')
            AND policy_scope = CONCAT('PREPAID_', identification_level)
            AND expires_at IS NULL AND max_amount_cents IS NULL AND single_use IS NULL AND allowed_merchant_id IS NULL)
        OR (card_type = 'VIRTUAL' AND policy_scope = 'VIRTUAL' AND account_id IS NOT NULL
            AND prepaid_balance_id IS NULL AND identification_level IS NULL AND expires_at IS NOT NULL
            AND expires_at > issued_at AND max_amount_cents IS NOT NULL AND max_amount_cents > 0
            AND single_use IS NOT NULL AND (allowed_merchant_id IS NULL OR TRIM(allowed_merchant_id) <> ''))
    ),
    CONSTRAINT ck_cards_used CHECK (status <> 'USED' OR (card_type = 'VIRTUAL' AND single_use = TRUE))
);

CREATE INDEX ix_cards_account ON cards (account_id);
CREATE INDEX ix_cards_holder ON cards (holder_id);
