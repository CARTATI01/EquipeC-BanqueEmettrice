# CFL-77 — Confirmation des paiements en ligne

Après les premiers contrôles, un paiement ONLINE attend la confirmation sans réserver de fonds.
Le Switch appelle `POST /api/authorizations/{transactionId}/otp` avec son JWT technique,
`X-Correlation-ID`, `Idempotency-Key` et le champ JSON `otp` de six chiffres au format texte.

| Situation | Résultat |
| --- | --- |
| Première ou deuxième erreur avant expiration | EN_ATTENTE / OTP_REQUIRED |
| Troisième erreur ou confirmation à partir de 300 secondes | REFUSEE / INVALID_OTP |
| Code valide | Nouveaux contrôles de carte, solde et plafonds avant réservation |
| Code mal formé | HTTP 400 sans consommer d’essai |
| Nouvelle tentative après décision définitive | HTTP 409 |

L’expiration est constatée à la validation. Aucun traitement planifié ne modifie les paiements abandonnés.
Chaque nouvelle saisie exige une nouvelle clé. Une répétition réseau conserve sa clé
et reçoit la décision initiale sans nouvel essai. Pour PAYMENT_OTP, seul le transactionId
entre dans la requête canonique. La réponse mémorisée contient uniquement la décision
(transactionId, status, reason, authorizationCode selon le résultat).

## Configuration et livraison

Fournir ISSUER_PAYMENT_OTP_KEY via le gestionnaire de secrets, avec au moins 32 octets
aléatoires encodés en Base64 et indépendants des clés JWT et JWE.
ISSUER_PAYMENT_OTP_KEY_VERSION identifie la clé active. Une rotation rend les anciens
challenges indisponibles tant que leur version diffère. Prévoir la fin des challenges en cours.
Seul le vérificateur HMAC-SHA256 lié au paiement est persisté pour contrôler le code.

Le socle doit encore fournir le contrat de transmission au titulaire via son UUID.
Sans clé ou implémentation de OtpDeliveryService, la demande nécessitant un envoi
échoue en HTTP 503. Seuls les tests disposent d’un expéditeur simulé.
L’envoi est synchrone avant validation de la transaction SQL. Une erreur de livraison
annule la transaction. Si la validation SQL échoue après l’envoi, le code reçu est inutilisable.
Ne jamais journaliser les corps de requête ni les secrets.
