# CFL-78 — Capture intégrale

Le Switch appelle `POST /api/transactions/{transactionId}/capture` avec son JWT de service,
`X-Correlation-ID` et `Idempotency-Key` (16 à 128 caractères). Exemple de corps pour 150 MAD

```json
{"operationId":"B-CAP-000001","amount":15000,"currency":"MAD"}
```

Le succès retourne HTTP 200 avec la décision `CAPTUREE`. Une entrée invalide donne 400,
un accès non authentifié ou interdit 401 ou 403, une transaction inconnue 404,
un état, montant, devise ou rejeu incompatible 409 et une indisponibilité technique 503.
Le contrat interne et la configuration de sécurité du Switch restent inchangés.

Le service interne `PaymentCaptureService.capture` traite une transaction `AUTORISEE`
avec une réservation `ACTIVE`. Il exige le montant autorisé en centimes entiers et
la même devise. Le `transactionId` fourni par A reste inchangé.

Dans une transaction PostgreSQL READ COMMITTED, le service verrouille successivement
le périmètre d’idempotence, le `transactionId` et la source de financement.
`FundingSource.capture` diminue le solde comptable et la réserve du même montant.
Le disponible reste donc inchangé. Le journal enregistre un débit définitif
`CAPTURE` portant l’`operationId` et le `transactionId`. Le paiement devient
`CAPTUREE`, la réservation devient `CAPTURED` et les plafonds journalier et mensuel
de la période d’autorisation passent du réservé au consommé. Toute erreur annule
ces effets et l’enregistrement de rejeu.

## Rejeu

Le périmètre associe l’identité technique du Switch, `PAYMENT_CAPTURE`,
`payments` et la clé d’idempotence. Le calcul de `requestHash` utilise uniquement
le tableau JSON ordonné `[transactionId, operationId, amount, currency]`.
Le `responseSnapshot` contient exclusivement les champs non nuls de la décision
`transactionId`, `status`, `reason` et `authorizationCode`. Ces représentations
excluent les données de carte, les enveloppes JWE, les OTP et les jetons.

Une répétition identique avec la même clé restitue la décision initiale.
Changer les données avec cette clé provoque un conflit. Après une réponse perdue,
conserver les mêmes identifiants, la même clé et le même contenu pour la reprise.

## Comportement local et points ouverts

La capture et la libération interne utilisent le même verrou de transaction.
La première transition validée empêche une seconde modification incompatible.
Une nouvelle clé sur un paiement déjà capturé donne 409 sans débit supplémentaire.
Ces choix locaux restent à coordonner avec B dans le brouillon externe v0.2.1.
Le Switch reste responsable de l’appel et de ses délais réseau.

## Régression

Depuis la racine avec Docker démarré, lancer la suite Issuer Core sous PowerShell

```powershell
mvn -pl issuer-core-service "-Dapi.version=1.44" "-Dcfl33.postgres.tests=true" "-Dcfl77.mailpit.tests=true" test
```
