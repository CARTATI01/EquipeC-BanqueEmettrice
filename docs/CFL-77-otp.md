# CFL-77 — Confirmation des paiements en ligne

Après les premiers contrôles, un paiement ONLINE attend la confirmation sans réserver de fonds.
Le Switch appelle `POST /api/authorizations/{transactionId}/otp` avec son JWT technique,
`X-Correlation-ID`, `Idempotency-Key` et le champ JSON `otp` de six chiffres au format texte.

| Situation | Résultat |
| --- | --- |
| Première ou deuxième erreur avant expiration | EN_ATTENTE / OTP_REQUIRED |
| Troisième erreur ou confirmation à partir de 180 secondes | REFUSEE / INVALID_OTP |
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

En développement, Docker Compose active `ISSUER_PAYMENT_OTP_MAILPIT=true` avec le profil
`docker`. Après configuration de la clé, lancer `docker compose up -d --build issuer-core-service`.
Le service envoie les six chiffres à `<UUID-du-titulaire>@example.test` via `mailpit:1025`.
Cette adresse fictive est construite localement sans interroger le User Service.
Ouvrir [Mailpit](http://127.0.0.1:8025) et rechercher le destinataire après la demande ONLINE.
Saisir le code dans les trois minutes. La boîte est commune à tous les titulaires fictifs.
La réserver au développement isolé. Son stockage en mémoire est temporaire et le nettoyage
périodique cible les messages de plus d’une heure. Le code expire après trois minutes.

Sans clé ou sans expéditeur actif, la demande nécessitant un envoi échoue en HTTP 503.
Hors simulation, le canal de remise reste à définir avec le socle.
L’envoi est synchrone avant validation de la transaction SQL. Une erreur de livraison
annule la transaction. Si la validation SQL échoue après l’envoi, le code reçu est inutilisable.
Ne jamais journaliser les corps de requête ni les secrets.

Le test SMTP isolé utilise Docker et se lance depuis la racine avec
`mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentMailpitTests" test`.

Pour vérifier les deux routes d’autorisation avec PostgreSQL et Mailpit temporaires, lancer
depuis la racine sous PowerShell

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentTransactionPostgresTests#confirmOnlinePaymentFromMailpitOnce" test
```

MockMvc appelle les contrôleurs avec une identité Switch simulée et un vérificateur JWE de test.
Le scénario lit le code reçu par SMTP, confirme le paiement et rejoue chaque requête.
Il vérifie la réception d’un seul message, le solde inchangé pendant l’attente et une seule
réservation après confirmation. Il ne sollicite ni le Switch déployé ni la boîte Mailpit de Compose.
