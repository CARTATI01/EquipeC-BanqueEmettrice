# CFL-80 — Annulation d’un paiement

Le Switch appelle `POST /api/transactions/{transactionId}/reversal` avec le JWT
de service, `X-Correlation-ID` et `Idempotency-Key` (16 à 128 caractères).
Il conserve le `transactionId` de A. Après un timeout B–C, il utilise le motif
`ISSUER_TIMEOUT`. Une annulation demandée par A utilise `MERCHANT_CANCELLATION`.

```json
{"operationId":"B-REV-000001","reason":"ISSUER_TIMEOUT"}
```

Exemple de réponse HTTP 200

```json
{"transactionId":"TXN-2026-000001","status":"ANNULEE","reason":"ISSUER_TIMEOUT"}
```

## Transitions

| État initial | Traitement |
| --- | --- |
| Transaction inconnue | Enregistrer une annulation anticipée durable par transactionId. Une autorisation tardive reçoit ANNULEE sans créer de réservation. |
| EN_ATTENTE | Invalider le challenge OTP en attente et passer à ANNULEE sans toucher aux soldes. |
| AUTORISEE | Passer à ANNULEE, libérer la réservation et les plafonds de la période d’autorisation. Le solde comptable reste inchangé. |
| ANNULEE avec le même reversal | Restituer la décision sans effet financier supplémentaire. |
| REFUSEE, CAPTUREE ou REMBOURSEE | HTTP 409. Aucun crédit. Après capture, seul un remboursement autorisé peut restituer les fonds. |

Un corps ou des en-têtes invalides donnent 400, une authentification absente
ou insuffisante 401 ou 403 et une indisponibilité technique 503.
L’absence de paiement au moment du reversal est validée comme annulation anticipée
selon le brouillon externe v0.2.1. Le Switch doit investiguer un conflit après
un timeout avant toute autre opération financière.

## Reprise et concurrence

En cas de réponse perdue, renvoyer la même demande avec les mêmes identifiants
et la même clé. Le délai B–C de cinq secondes est une proposition interéquipes.
Une réponse EN_ATTENTE ne constitue pas un timeout réseau.

Le périmètre d’idempotence comprend l’identité technique du Switch, `PAYMENT_REVERSAL`,
`payments` et la clé. Le calcul de `requestHash` utilise exclusivement le tableau JSON
ordonné `[transactionId, operationId, reason]`. Le `responseSnapshot` contient uniquement
`transactionId`, `status` et `reason`. Aucun secret, jeton, OTP, JWE ni donnée de carte
ne figure dans ces représentations.

La même clé avec une demande différente donne 409 IDEMPOTENCY_CONFLICT.
Le comportement local avec une nouvelle clé conserve la première décision si
la transaction, l’opération et le motif sont identiques. Un changement de motif
ou d’opération pour une transaction déjà annulée donne 409.

Le verrou PostgreSQL sur le transactionId est partagé avec l’autorisation, l’OTP
et la capture. La première transition validée exclut une transition incompatible.
Si nécessaire, le service verrouille ensuite la source. La décision, la libération
et la trace d’annulation appartiennent à la même transaction Spring.
Une erreur entraîne leur rollback. Le rejeu entre clés et l’arbitrage des requêtes
concurrentes restent à confirmer avec B.

## Tests

Depuis la racine, avec Docker démarré, lancer sous PowerShell

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentTransactionPostgresTests,PaymentAuthorizationSecurityTests" test
```
