# CFL-82 — Accès concurrents aux soldes et provisions

## Garanties existantes dans Issuer Core

Chaque opération de paiement utilise une transaction Spring en isolation
`READ_COMMITTED`. Les verrous sont conservés jusqu’au commit ou au rollback.
Les opérations suivent cet ordre lorsqu’elles ont besoin des trois verrous.

1. `IdempotencyService` sérialise les reprises dans le périmètre de la clé et restitue la réponse déjà enregistrée.
2. `PaymentTransactionRepository.lockTransactionId` verrouille la référence externe par un verrou transactionnel PostgreSQL, même avant l’insertion du paiement.
3. `FundingSourceLockingImpl.findByIdForUpdate` exécute `SELECT ... FOR UPDATE` sur la ligne racine de `funding_sources` avant le chargement JPA. Deux paiements distincts sur un même compte ou une même provision passent ainsi par le même verrou.

Le dépôt Spring Data refuse une source déjà chargée dans le contexte de persistance
avant la prise du verrou. Le champ JPA `@Version` protège également contre les
mises à jour d’une version obsolète. La migration V5 impose en base
`0 <= reserved_amount <= booked_balance`.

## Opérations susceptibles de se chevaucher

| Opération | Contrôle dans la transaction | Effet attendu |
| --- | --- | --- |
| Autorisation ou confirmation OTP | Relire le disponible et les plafonds sous verrou. `FundingSource.reserve` vérifie à nouveau le disponible. | Une demande insuffisamment provisionnée est refusée sans réservation. |
| Capture | Vérifier le paiement autorisé et la réservation active correspondant au montant et à la source. | Déduire le montant du comptable et du réservé, conserver le disponible et enregistrer un seul débit. |
| Annulation | Vérifier l’état du paiement sous le même verrou de transaction que la capture. | Libérer la réservation et les plafonds sans mouvement comptable. |
| Remboursement | Verrouiller la source originale et relire les crédits cumulés sur la capture. | Créditer une seule fois sans dépasser le montant capturé. |

Dans le comportement local actuel, une capture et une annulation incompatibles
ne peuvent pas toutes deux aboutir. La première transition validée exclut la seconde.
La règle de priorité interéquipes reste à confirmer avec B. Deux opérations portant
sur des paiements distincts doivent en revanche conserver tous leurs effets valides.

Le journal vérifie que la source fournie est verrouillée. Une erreur après insertion
du débit annule aussi la modification du solde, de la réservation, des plafonds et
du résultat de rejeu. La reprise doit conserver les mêmes identifiants et la même clé.

## Vérification PostgreSQL

Les tests de `PaymentTransactionPostgresTests` démarrent deux appels sur des threads
distincts synchronisés par une barrière. Chaque service ouvre sa propre transaction.
Les assertions relisent les données après la fin des appels.

| Cas complémentaire | Résultat attendu en MAD |
| --- | --- |
| Deux achats de 200 sur une provision de 250 | Un accord, un refus pour fonds insuffisants, 50 disponibles puis 250 après annulation. |
| Capture de 600 et annulation de 300 sur deux paiements d’un compte à 1 000 | Un débit de 600, aucune réserve restante, 400 disponibles. |
| Capture de 600 en échec après écriture et réservation simultanée de 400 sur un compte à 1 000 | Aucun débit après rollback, 1 000 réservés. Après reprise, 400 comptabilisés et réservés, disponible nul. |

Pour ces trois cas, le montant réservé doit également égaler la somme des réservations
actives. Les tests existants couvrent la concurrence sur un même paiement, les
rejeux, les canaux wallet et terminal, le code OTP et les remboursements.

Depuis la racine avec Docker démarré, exécuter sous PowerShell

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentTransactionPostgresTests" test
```
