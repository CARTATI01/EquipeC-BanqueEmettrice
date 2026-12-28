REVOKE ALL ON TABLE public.prepaid_recharges FROM PUBLIC, issuer_core_app;
GRANT SELECT, INSERT ON TABLE public.prepaid_recharges TO issuer_core_app;
