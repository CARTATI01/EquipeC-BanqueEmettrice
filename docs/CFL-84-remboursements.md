# CFL-84 — Remboursements des paiements capturés

Le Switch appelle `POST /api/transactions/{transactionId}/refunds` avec son JWT
de service, `X-Correlation-ID` et `Idempotency-Key`. Il conserve le
`transactionId` de A et transmet l’identifiant de l’opération de remboursement
de A dans `refundId`. Chaque remboursement distinct a son propre identifiant
et sa propre clé. Une reprise conserve le corps et la clé d’origine.

Le contrôleur emploie `RefundRequest` et `DecisionResponse` conformément au
brouillon externe v0.2.1. Les montants échangés sont des centimes entiers.
Exemple de remboursement partiel pour une capture de 600 MAD

```json
{"refundId":"OP-REFUND-001","amount":12345,"currency":"MAD"}
```

| Opération | Crédit effectif | Cumul | Statut renvoyé |
| --- | ---: | ---: | --- |
| Premier remboursement | 123,45 MAD | 123,45 MAD | CAPTUREE |
| Second remboursement distinct | 476,55 MAD | 600,00 MAD | REMBOURSEE |
| Rejeu du premier remboursement | 0,00 MAD | 600,00 MAD | CAPTUREE |

Le rejeu renvoie la réponse historique. Le paiement reste intégralement
remboursé en base. Un crédit supplémentaire, même d’un centime, est rejeté.

## Garanties transactionnelles

Sous les verrous de [CFL-82](CFL-82-concurrence.md), le service vérifie le statut,
la devise, la source initiale et le cumul calculé sur les écritures définitives.
Chaque ligne `refunds` référence un crédit `REFUND` dont `original_entry_id`
désigne le débit de capture. Le crédit, la ligne de remboursement, le statut
et la [réponse de rejeu](CFL-81-idempotence.md) sont validés ensemble.
Une erreur avant commit annule l’ensemble. La reprise utilise la même clé.

Une carte prépayée retrouve sa provision. Une carte virtuelle expirée peut
donner lieu à un crédit sur le compte initial actif, selon [CFL-83](CFL-83-cartes.md).
Un remboursement ne réactive pas une carte expirée ou consommée.
Une source inactive entraîne un conflit. La procédure de régularisation sur
compte clôturé reste à valider entre équipes.

## Réponses et contrôles

| HTTP | Cas |
| --- | --- |
| 200 | Remboursement accepté ou réponse initiale rejouée |
| 400 | Montant invalide, données ou en-têtes obligatoires manquants |
| 401 / 403 | Authentification absente ou appelant non autorisé |
| 404 | Transaction inconnue |
| 409 | Paiement non capturé, cumul dépassé, devise incompatible ou conflit de rejeu |
| 503 | Indisponibilité technique |

Les tests de sécurité utilisent un JWT Switch de test. Les tests de persistance
utilisent PostgreSQL temporaire et vérifient notamment deux crédits complémentaires
concurrents, leurs références comptables et un échec après écriture avant commit.

Depuis la racine du dépôt, avec Docker démarré

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentTransactionPostgresTests,PaymentAuthorizationSecurityTests,PaymentRefundServiceTests" test
```
