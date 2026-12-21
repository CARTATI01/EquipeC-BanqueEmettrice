CREATE TABLE bank_accounts (
    id UUID NOT NULL,
    account_number VARCHAR(16) NOT NULL,
    opened_by UUID NOT NULL,
    opened_at TIMESTAMP WITH TIME ZONE NOT NULL,
    closed_by UUID,
    closed_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_bank_accounts PRIMARY KEY (id),
    CONSTRAINT fk_bank_accounts_funding_source FOREIGN KEY (id) REFERENCES funding_sources (id),
    CONSTRAINT uk_bank_accounts_account_number UNIQUE (account_number),
    CONSTRAINT ck_bank_accounts_number_format CHECK (
        CHAR_LENGTH(account_number) = 16 AND REGEXP_LIKE(account_number, '^CPT-[0-9]{12}$')
    ),
    CONSTRAINT ck_bank_accounts_closure_pair CHECK ((closed_by IS NULL) = (closed_at IS NULL)),
    CONSTRAINT ck_bank_accounts_closure_time CHECK (closed_at >= opened_at)
);

CREATE SEQUENCE bank_account_number_seq AS BIGINT
    START WITH 1 INCREMENT BY 1 MINVALUE 1 MAXVALUE 999999999999 NO CYCLE;
