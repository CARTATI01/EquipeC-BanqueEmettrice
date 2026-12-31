# Reconciliation Service — fondations

## Base et périmètre

La base commune observée est `b5458f5` sur `feat/CFL-31-banking-domain`.
Une branche de travail dédiée peut partir de ce commit validé, sous la
forme `feat/<ticket-reconciliation>-foundations` dès que la clé Jira
est confirmée. Aucun changement de branche n'est nécessaire pour relire
cette livraison.

Le CDC demande la réception du fichier de compensation de fin de journée
et l'exécution d'un batch. Le contrat B v0.2.1, le brouillon externe C
v0.2.0 et le contrat interne du dépôt distinguent l'import des exécutions.
Les montants JSON sont des centimes int64 non négatifs. Le CDC prévoit
BigDecimal dans le domaine et des dates échangées en UTC. Le diagramme V3
relie le fichier à ses lignes et l'exécution aux écarts. La comparaison,
les écarts, les résolutions et les rapports relèvent du binôme.

```mermaid
classDiagram
    class CompensationFile {
        UUID id
        String fileId
        LocalDate businessDate
        Instant receivedAt
        CompensationFileStatus status
    }
    class CompensationEntry {
        UUID id
        int position
        String operationId
        String transactionId
        long amountCents
        String currency
        CompensationEntryType type
    }
    class ReconciliationBatch {
        UUID id
        Instant createdAt
        Instant startedAt
        Instant finishedAt
        ReconciliationBatchStatus status
    }
    CompensationFile "1" *-- "0..*" CompensationEntry
    CompensationFile "1" <-- "0..*" ReconciliationBatch
```

## Persistance et lecture pour le binôme

- `CompensationFileRepository.findByFileId` retrouve l'identifiant
  contractuel stable. La contrainte unique arbitre les écritures concurrentes.
  L'import HTTP conserve le reçu initial `RECEIVED`, indépendamment de
  la validation ultérieure du fichier.
- `CompensationEntryRepository.findByFile_FileIdOrderByPositionAsc` renvoie
  une tranche paginée avec l'ordre de réception. Les doublons d'opération
  ou de transaction restent dans le fichier. Les identifiants reçus ne
  sont ni convertis en UUID ni normalisés.
- `CompensationEntry.Input` reçoit un BigDecimal en unité monétaire.
  Le futur mapper convertira le long contractuel par `BigDecimal.valueOf(cents, 2)`.
  La conversion vers BIGINT est exacte. Une fraction de centime, un dépassement
  ou un montant négatif sont refusés. Le zéro et les devises de trois caractères
  restent représentables conformément aux schémas.
- `ReconciliationBatchRepository.findById` retrouve une exécution et
  `findByFile_FileIdOrderByCreatedAtDescIdDesc` parcourt l'historique.
  Une relance crée une nouvelle exécution. Les changements de statut
  s'appliquent à une entité chargée dans une transaction et protégée par
  la version optimiste. L'association JPA doit être lue avant la fin de
  la transaction. Aucun mécanisme d'arbitrage de planification n'est activé.
- Les nouveaux fichiers démarrent en RECEIVED, puis sont VALIDATED ou
  REJECTED. Un batch démarre en PENDING, passe à RUNNING et se termine
  en COMPLETED ou FAILED. Les dates d'exécution sont conservées.
  L'orchestrateur persiste PENDING puis RUNNING avant le résultat terminal.

V1 crée les tables communes à H2 et PostgreSQL. V2 applique les garanties
PostgreSQL. Le nombre annoncé et les positions rendent impossible l'ajout
de lignes à un import déjà commité. Un trigger différé refuse les imports
partiels en fin de transaction. Le rôle applicatif conserve SELECT et
INSERT, ainsi que l'UPDATE des seules colonnes de cycle de vie. Les
suppression et la modification du contenu importé sont interdites.
Les historiques de tentatives de batch sont conservés.

## Réception HTTP de compensation

`POST /api/compensation/files` attend un Bearer du Switch, un
`Idempotency-Key` de 16 à 128 caractères et un `X-Correlation-ID`
non vide. Fournir une occurrence unique de chaque en-tête. La
corrélation est renvoyée sans changement sur le succès et ne change
pas l'identité d'une reprise. L'endpoint renvoie `201` et
`{fileId, status}`. Le reçu initial est toujours `RECEIVED`.
Un contenu différent pour le même fichier ou la réutilisation d'une
clé avec un autre contenu retourne `409 IDEMPOTENCY_CONFLICT`.
Une nouvelle clé sur un fichier identique est liée dans la même
transaction au résultat historique.

V3 ajoute les associations d'idempotence et V4 accorde SELECT et INSERT
au rôle applicatif. La clé est conservée sous forme d'empreinte. Le
contenu est condensé en SHA-256 selon un format interne versionné et
déterministe. La date, les identifiants, montants exacts, devises, types,
l'ordre et la multiplicité des lignes entrent dans ce calcul. Il ne
sert pas de checksum du transport. Le fichier, les lignes et la
liaison idempotente sont validés dans la même transaction.

La route vérifie son appelant avant de lire le corps. L'adaptateur JWT
de `CompensationSwitchAuthenticator` reste désactivé par défaut.
En son absence, un Bearer bien formé reçoit `503`. Un Bearer absent ou
invalide reçoit `401` et un jeton signé destiné à un autre usage
reçoit `403`. Aucun token fictif n'est accepté en production.
La documentation est visible avec le profil `swagger` à
`/v3/api-docs` et `/swagger-ui.html`.

### Profil JWT technique B–C

Après accord interéquipes, renseigner les propriétés suivantes par
configuration externe :

| Propriété | Valeur attendue |
| --- | --- |
| `reconciliation.switch-jwt.enabled` | `true` uniquement après validation du profil et du secret |
| `reconciliation.switch-jwt.issuer` | Claim `iss` exact convenu avec B |
| `reconciliation.switch-jwt.subject` | Claim `sub` exact du microservice émetteur confirmé par B |
| `reconciliation.switch-jwt.secret-base64` | Secret interservices dédié, encodé en Base64, d'au moins 32 octets après décodage |

Le secret doit rester hors Git et distinct du secret JWT du User Service.
La signature est limitée à HS256. Le JWT doit avoir une échéance `exp`
future, l'audience unique `reconciliation-service`, `role=ROLE_SWITCH`
et `token_type=SERVICE`. L'audience seule ou dans un tableau d'un élément
est acceptée. Si `nbf` est présent, sa date d'effet est vérifiée. Une
activation explicite avec un paramètre manquant ou une clé invalide
empêche le démarrage.

L'essai réel devra utiliser un jeton émis par le microservice B confirmé.
Le checksum de transport et la signature HMAC du fichier restent des
sujets séparés de la signature JWT.

## Configuration et points ouverts

### Orchestration des batches

- `POST /api/reconciliation/batches` accepte `{"fileId": "..."}` avec
  une clé `Idempotency-Key` obligatoire et renvoie `202` avec `batchId`,
  `fileId` et `status`. `GET /api/reconciliation/batches/{id}`
  retourne l'état courant.
- Le Bearer est vérifié par `GET /api/users/me` de User Service.
  Seul le profil ADMIN actif est admis. L'UUID authentifié et l'empreinte
  de la clé délimitent le rejeu. Aucune identité issue d'un header
  personnalisé ou du corps n'est utilisée. Configurer
  `reconciliation.user-service.base-url` et, au besoin, les délais
  `connect-timeout` et `read-timeout`. HTTP est réservé au développement
  isolé. Utiliser TLS avec validation du certificat hors développement.
- Le lancement exige un fichier déjà VALIDATED. Il ne valide aucun fichier,
  ne simule aucun contrôle d'intégrité et refuse RECEIVED ou REJECTED.
  V5 mémorise la liaison d'idempotence avec le batch. V6 ajoute les
  permissions et l'unicité PostgreSQL d'une exécution PENDING ou RUNNING
  par fichier. La transaction verrouille le fichier et crée le batch et sa
  liaison ensemble. Une même clé pour le même ADMIN et fichier retrouve
  le même batch avec son état courant. Réutiliser la clé pour un autre
  fichier, ou lancer une autre exécution pendant un batch actif, donne 409.
- Le binôme fournit un bean `ReconciliationBatchEngine` unique.
  `execute(Execution)` reçoit les identifiants et la date métier.
  Le travail se fait après le commit du lancement, hors transaction
  d'orchestration. Le moteur gère ses écritures et ne retourne qu'après
  leur validation. Le worker conserve les transitions PENDING, RUNNING,
  puis COMPLETED ou FAILED. Sans moteur unique, une nouvelle demande
  reçoit 503 et aucun batch n'est créé.
- Le worker traite les demandes manuelles sur un exécuteur local à
  capacité bornée. Une saturation rend la tentative FAILED et renvoie
  503. La reprise automatique d'un batch interrompu par un arrêt du
  processus reste à concevoir avec le moteur. Ne pas réexécuter
  implicitement un batch RUNNING lors du démarrage.
- `reconciliation.batch.schedule.cron` prépare le créneau
  `0 5 0 * * *` en UTC. `reconciliation.batch.schedule.enabled`
  vaut false. Aucun déclencheur n'est enregistré. L'activation est
  refusée tant que les règles de sélection des fichiers et le moteur
  automatique ne sont pas raccordés.

Le profil docker utilise la base `reconciliation` et les rôles
`reconciliation_app` et `reconciliation_flyway` existants. Flyway charge
`classpath:db/migration,classpath:db/postgresql`. Hibernate valide le
schéma. Les profils local et test H2 utilisent uniquement les migrations
communes. V1 à V6 sont propres à Reconciliation Service et indépendantes
des versions Flyway d'Issuer Core.

`reconciliation.business-day.cutoff` vaut `00:00` par défaut.
Une journée D se clôture à l'heure UTC configurée le jour D+1.
`reconciliation.business-day.grace-period` vaut `0s` par défaut et
peut être défini en durée Spring Boot. Ces limites sont disponibles
pour l'orchestration future. Elles ne déclenchent aucune tâche et ne
classent aucune ligne en opération tardive.

La simulation accepte explicitement les fichiers avec `entries: []`.
Le checksum de transport SHA-256, la signature HMAC, les totaux, les
dates d'origine des opérations tardives et la configuration effective
du Bearer interservices restent soumis à validation. Aucun de ces
champs n'a été ajouté au contrat partagé.

```powershell
mvn -pl reconciliation-service "-Dreconciliation.postgres.tests=true" "-Dapi.version=1.44" test
```
