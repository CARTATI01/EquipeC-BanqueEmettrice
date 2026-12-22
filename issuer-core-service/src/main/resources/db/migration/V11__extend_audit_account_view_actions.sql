ALTER TABLE audit_events DROP CONSTRAINT ck_audit_action;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_action CHECK (action IN (
    'ACCOUNT_OPENING', 'ACCOUNT_CLOSURE', 'ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING',
    'ACCOUNT_LIST_VIEW', 'ACCOUNT_VIEW', 'ACCOUNT_BALANCE_VIEW'
));

ALTER TABLE audit_events DROP CONSTRAINT ck_audit_resource;
ALTER TABLE audit_events ADD CONSTRAINT ck_audit_resource CHECK (
    (action = 'ACCOUNT_LIST_VIEW' AND resource_type = 'CLIENT')
    OR (action = 'ACCOUNT_OPENING' AND outcome <> 'SUCCESS' AND resource_type = 'CLIENT')
    OR ((action NOT IN ('ACCOUNT_OPENING', 'ACCOUNT_LIST_VIEW')
         OR (action = 'ACCOUNT_OPENING' AND outcome = 'SUCCESS')) AND resource_type = 'BANK_ACCOUNT')
);
