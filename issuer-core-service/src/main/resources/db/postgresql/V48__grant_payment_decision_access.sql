-- PostgreSQL preserves the V46 column grant when decision_code is renamed.
GRANT UPDATE (authorization_code, decision_reason) ON payment_transactions TO issuer_core_app;
