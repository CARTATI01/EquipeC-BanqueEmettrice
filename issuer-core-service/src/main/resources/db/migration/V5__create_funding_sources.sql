CREATE TABLE funding_sources (
    id UUID NOT NULL,
    holder_id UUID NOT NULL,
    booked_balance NUMERIC(19,2) NOT NULL,
    reserved_amount NUMERIC(19,2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(7) NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT pk_funding_sources PRIMARY KEY (id),
    CONSTRAINT ck_funding_sources_booked_balance CHECK (booked_balance BETWEEN 0 AND 92233720368547758.07),
    CONSTRAINT ck_funding_sources_reserved_amount CHECK (reserved_amount BETWEEN 0 AND booked_balance),
    CONSTRAINT ck_funding_sources_currency CHECK (currency = 'MAD'),
    CONSTRAINT ck_funding_sources_status CHECK (status IN ('ACTIVE', 'BLOCKED', 'CLOSED')),
    CONSTRAINT ck_funding_sources_closed_balances CHECK (status <> 'CLOSED' OR (booked_balance = 0 AND reserved_amount = 0))
);
