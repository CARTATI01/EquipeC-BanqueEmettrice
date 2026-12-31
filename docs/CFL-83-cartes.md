# CFL-83 — Paiements prépayés et virtuels

## Carte prépayée rechargeable

La source de financement d’une carte prépayée est sa provision propre.
La politique associée à l’émission correspond au niveau ANONYMOUS ou VERIFIED.
Le solde disponible est vérifié sous le verrou de la provision, avant les plafonds
journalier et mensuel. Les motifs respectifs sont `INSUFFICIENT_FUNDS` et
`LIMIT_EXCEEDED`. Une réservation ne débite pas le solde comptable.

Le paiement et la recharge verrouillent la même ligne de `funding_sources`.
Le montant crédité par la recharge et la réservation du paiement sont donc
conservés si les deux sont acceptés. La capture débite cette provision.
Le reversal libère le montant réservé et conserve les recharges effectuées.

## Carte virtuelle

Le contrôle est effectué à la demande initiale et de nouveau après un OTP valide,
sous le verrou du compte. Une décision de refus renvoie HTTP 200 avec le statut
`REFUSEE`, sans réservation. Un rejeu identique conserve cette décision.

| Situation | Motif |
| --- | --- |
| Instant d’expiration atteint, y compris pendant l’attente OTP | `CARD_EXPIRED` |
| Commerçant différent du commerçant autorisé | `MERCHANT_NOT_ALLOWED` |
| Montant supérieur au budget restant de la carte | `VIRTUAL_BUDGET_EXCEEDED` |
| Carte à usage unique déjà consommée par capture | `CARD_ALREADY_USED` |

La migration V52 étend la contrainte des refus aux trois motifs virtuels
proposés dans le brouillon externe v0.2.1. Leur adoption commune reste à confirmer
avec A et B. Les contrats OpenAPI restent inchangés.

Le budget tient compte des réservations actives et des captures nettes des
remboursements. Il est indépendant des plafonds bancaires. Une réservation
active sur une carte à usage unique entraîne HTTP 409 pour un nouvel achat.
Une annulation peut libérer la carte avant capture. Un remboursement ne réactive
jamais une carte consommée ou expirée.

Pour une carte expirée, le remboursement partiel ou total d’une capture crédite
la source initiale si elle reste active. Aucun autre compte n’est choisi.
La procédure pour une source clôturée reste à valider.

## Vérification

Les tests PostgreSQL utilisent les services de recharge et de paiement réels.
Le contexte agent et la journalisation d’audit de la recharge sont simulés.
Une horloge contrôlée permet d’atteindre l’expiration sans attente réelle.

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" "-Dtest=PaymentTransactionPostgresTests" test
```
