INSERT INTO card_limit_policies (
    id, card_type, identification_level, policy_scope, revision,
    daily_cents, monthly_cents, provision_max_cents, virtual_budget_max_cents
) VALUES
    ('d8e28306-a1c7-42d0-8ec9-18cadf6adb61', 'CLASSIC', NULL, 'CLASSIC', 1, 500000, 3000000, NULL, NULL),
    ('e66011ce-18da-4146-994a-b61ae15046cf', 'PREPAID', 'ANONYMOUS', 'PREPAID_ANONYMOUS', 1, 50000, 200000, 100000, NULL),
    ('494a4163-5062-420b-8cbd-083ab88e9d60', 'PREPAID', 'VERIFIED', 'PREPAID_VERIFIED', 1, 200000, 1000000, 2000000, NULL),
    ('c3115856-d779-4c96-9229-22b807e27f87', 'VIRTUAL', NULL, 'VIRTUAL', 1, 500000, 3000000, NULL, 500000);
