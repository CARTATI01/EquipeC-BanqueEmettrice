# CFL-81 — Idempotence des paiements

Le Switch transmet le `transactionId` original de A et conserve la même
`Idempotency-Key` lors d’une reprise réseau. Le service identifie une demande
par l’acteur authentifié, le type d’opération, la ressource `payments` et la clé.
Une même clé dans cette portée restitue la décision initiale si l’empreinte
correspond. Une empreinte différente entraîne un conflit d’idempotence.

## Champs inclus dans requestHash

Chaque ligne décrit un tableau JSON ordonné. Les montants sont des centimes entiers.

| Opération | Champs dans l’ordre |
| --- | --- |
| PAYMENT_AUTHORIZATION | transactionId, amount, currency, merchantId, channel, identifiant interne de la carte vérifiée |
| PAYMENT_OTP | transactionId |
| PAYMENT_CAPTURE | transactionId, operationId, amount, currency |
| PAYMENT_REVERSAL | transactionId, operationId, reason |
| PAYMENT_REFUND | transactionId, refundId, amount, currency |

Une réservation fait partie de la décision d’autorisation. Une nouvelle saisie OTP
exige une nouvelle clé. Une reprise technique conserve la précédente.
Le `responseSnapshot` de décision contient uniquement les champs non nuls
`transactionId`, `status`, `reason` et `authorizationCode`. Le reversal omet
`authorizationCode`. Les deux représentations excluent PAN, CVV, date d’expiration,
OTP, enveloppe JWE, jeton et corps brut.

## Concurrence et unicité

La transaction Spring READ COMMITTED prend le verrou du périmètre d’idempotence
avant de consulter le résultat. Un traitement inédit verrouille ensuite le
`transactionId`, puis la source en cas de mouvement. Les écritures, la décision
et son enregistrement de rejeu sont validés ou annulés ensemble.

Les contraintes Flyway existantes couvrent le périmètre de clé (V3), l’écriture
par source, type et opération (V14), la transaction externe (V47), la réservation
par paiement, l’annulation par transaction et le remboursement par couple
paiement et refundId (V49). Le service de remboursement relit le cumul du journal
sous verrou et refuse tout dépassement. Une source inactive ne reçoit aucun crédit.
La procédure pour les comptes clôturés reste à valider.

## Remboursements

Le Switch conserve l’identifiant d’opération de A dans `refundId`.
Deux remboursements distincts utilisent deux identifiants et deux clés.
Le service interne crédite la source de la capture. Un remboursement partiel
laisse le paiement CAPTUREE. Le dernier crédit qui atteint la totalité donne
REMBOURSEE. Rejouer ensuite le premier remboursement avec sa clé initiale
renvoie CAPTUREE sans nouveau crédit. Le statut courant reste REMBOURSEE.

Le Switch appelle `POST /api/transactions/{transactionId}/refunds` avec son JWT
de service, `X-Correlation-ID` et `Idempotency-Key` de 16 à 128 caractères.
Exemple de requête pour 150,01 MAD

```json
{"refundId":"OP-REFUND-001","amount":15001,"currency":"MAD"}
```

Les contrats demandent de conserver la même clé pour une reprise.
Le brouillon externe interdit une nouvelle clé en cas de résultat incertain.
Le choix local pour un refundId déjà enregistré sous une autre clé est HTTP 409
sans crédit supplémentaire. Ce cas hors reprise normale reste à coordonner avec B.
Une transaction absente donne 404. Une capture manquante, une devise incompatible,
un dépassement du cumul ou une source inactive donnent 409.

## Tests

Pour exécuter les tests de paiement et d’idempotence sur PostgreSQL avec Docker
depuis la racine du dépôt sous PowerShell

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=Payment*Tests,IdempotencyServiceTests" test
```
