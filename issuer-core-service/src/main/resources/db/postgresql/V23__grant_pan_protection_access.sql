REVOKE ALL ON TABLE card_pan_protections, card_pan_fingerprints FROM PUBLIC, issuer_core_app;
GRANT INSERT ON TABLE card_pan_protections, card_pan_fingerprints TO issuer_core_app;
