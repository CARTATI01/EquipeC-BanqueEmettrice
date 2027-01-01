# CFL-100 — Lecture du journal Issuer Core

## État du raccordement

Le [contrat interne](../contracts/equipe-c-internal-openapi.yaml) définit
`GET /api/internal/ledger`. Le contrôleur et le client sont présents.
**Le flux réel est fermé** en attendant C-AD-04 et C-AD-06. La sécurité
d’Issuer Core refuse cette route par défaut. Aucun jeton utilisateur ne
doit être relayé. Le client exige un adaptateur `LedgerServiceAuthentication`
fourni par le socle. L’identité fictive des tests HTTP ne sert qu’au serveur local.

Avant activation, valider l’identité technique, l’authentification côté
émetteur, les permissions et le transport avec le socle. Fournir une
implémentation de `LedgerBusinessDay` après accord sur la clôture, le fuseau,
la grâce, les retards et l’instant de référence. Le lecteur SQL accepte une
borne de début incluse et une borne de fin exclue. Aucune heure de clôture
n’est fixée ici. Sans calendrier, le contrôleur isolé répond 503.

## Données et cohérence

La requête porte une date `businessDate` au format YYYY-MM-DD, un
`X-Correlation-ID` obligatoire et éventuellement `traceparent`.
Issuer Core lit sa propre base en une requête, dans l’ordre de création
puis d’UUID. Seuls les débits CAPTURE et crédits REFUND définitifs de
l’intervalle sont sélectionnés. Les montants sont des centimes entiers
int64 et les instants sont en UTC. Le remboursement conserve son
`refundId` dans `operationId` et le `transactionId` initial.

L’état courant est déduit du cumul des remboursements liés à la capture,
y compris hors de l’intervalle. Il vaut CAPTUREE jusqu’au remboursement
intégral puis REMBOURSEE. La capture reste visible. Deux lectures à des
instants différents peuvent donc restituer des états différents.

Le client convertit chaque ligne en `LedgerSnapshot` sans accès direct
à la base émettrice. Issuer Core fournit `fundingSourceId`, facultatif
dans OpenAPI mais nécessaire à l’unicité de CFL-99. Si ce champ manque,
la réponse entière est refusée. Confirmer cette exigence entre services.

## Configuration du client

| Propriété | Effet |
|---|---|
| `reconciliation.ledger.base-url` | Adresse du service, HTTPS par défaut. Aucun hôte ni chemin Gateway présumé. |
| `reconciliation.ledger.connect-timeout` | Durée positive explicite de connexion. |
| `reconciliation.ledger.read-timeout` | Durée positive explicite de lecture. |
| `reconciliation.ledger.allow-isolated-http` | Faux par défaut. HTTP limité au développement isolé. |

Sans configuration ni identité, aucune lecture réseau. Les valeurs des
délais restent à convenir. Les propositions du Switch pour une autorisation
de carte ne s’appliquent pas au journal. Le client ne suit pas les redirections
et ne programme aucune relance applicative.

## Traitement des erreurs

Seul un HTTP 200 avec tableau JSON vide représente zéro écriture.
Un 401 ou 403 indique un accès refusé, un 400, 404 ou 409 une demande
rejetée. Un délai dépassé ou un 503 indique une indisponibilité.
Une ligne invalide empêche la restitution de toute la liste. Le futur
moteur devra arrêter le batch sans produire de faux écarts ni publier
de résultats partiels. Ne pas journaliser les en-têtes ni les corps HTTP.

## Vérification

- `InternalLedgerControllerTests` contrôle le format et les paramètres
  du contrôleur isolé. `DelegatedSecurityTests` vérifie le refus d’accès.
- `IdentityVerificationPostgresTests.reconciliationReadsFinalEntriesOnlyAndKeepsCapturesAfterRefund`
  vérifie la lecture PostgreSQL et les remboursements.
- `IssuerLedgerClientTests` utilise un serveur HTTP local fictif pour
  contrôler le mapping, les erreurs et les délais.
- Après validation du socle, ajouter un test d’appel autorisé entre les deux
  services et vérifier les refus d’identités incorrectes.
