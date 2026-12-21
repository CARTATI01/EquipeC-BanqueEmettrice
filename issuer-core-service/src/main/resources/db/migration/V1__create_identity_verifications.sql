CREATE TABLE identity_verifications (
    id UUID NOT NULL,
    client_id UUID NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'UNVERIFIED',
    verified_by UUID,
    decided_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL,
    CONSTRAINT pk_identity_verifications PRIMARY KEY (id),
    CONSTRAINT uk_identity_verifications_client_id UNIQUE (client_id),
    CONSTRAINT ck_identity_verifications_status
        CHECK (status IN ('UNVERIFIED', 'VERIFIED', 'REJECTED')),
    CONSTRAINT ck_identity_verifications_decision CHECK (
        (status = 'UNVERIFIED' AND verified_by IS NULL AND decided_at IS NULL)
        OR (status IN ('VERIFIED', 'REJECTED') AND verified_by IS NOT NULL AND decided_at IS NOT NULL)
    )
);
