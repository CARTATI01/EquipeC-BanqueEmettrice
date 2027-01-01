# Reconciliation Service — fondations

## Base et périmètre

La livraison Personne 1 est sur `feat/reconciliation-foundations`, sur la
base commune `b5458f5`. Référence fonctionnelle `6ad0159`.

| Tickets | Commits | Périmètre |
| --- | --- | --- |
| CFL-89, CFL-90 | `05b56b4` | Domaine, persistance et import idempotent |
| CFL-91 | `700e01c` | Authentification JWT du Switch |
| CFL-92 | `5d30431` | Orchestration manuelle des batches |
| CFL-93 | `ddb55f2`, `6ad0159` | Preuves de transport et validation métier |
| CFL-94 | `675322c` | Journal d'audit et consultation ADMIN |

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
    class ReconciliationAuditEvent {
        UUID id
        Actor actor
        UUID actorId
        AuditAction action
        Resource resource
        UUID resourceId
        Instant occurredAt
        AuditOutcome outcome
        Reason reason
    }
    class ReconciliationBatchEngine {
        <<interface>>
        +execute(Execution execution) void
    }
    class CompensationIntegrityDecoder {
        <<interface>>
        +decode(byte[] envelope) Evidence
    }
    ReconciliationBatchService ..> ReconciliationBatchEngine
    ReconciliationBatchService ..> ReconciliationBatch
    CompensationIntegrityService ..> CompensationIntegrityDecoder
    CompensationIntegrityService ..> CompensationFile
    ReconciliationAuditWriter ..> ReconciliationAuditEvent
    ReconciliationAuditReadService ..> ReconciliationAuditEvent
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
  `CompensationImportService` convertit le long contractuel par `BigDecimal.valueOf(cents, 2)`.
  La conversion vers BIGINT est exacte. Une fraction de centime, un dépassement
  ou un montant négatif sont refusés. Le zéro et les devises de trois caractères
  restent représentables conformément aux schémas.
- `ReconciliationBatchRepository.findById` retrouve une exécution et
  `findByFile_FileIdOrderByCreatedAtDescIdDesc` parcourt l'historique.
  Une relance crée une nouvelle exécution. Les changements de statut
  s'appliquent à une entité chargée dans une transaction et protégée par
  la version optimiste. L'association JPA doit être lue avant la fin de
  la transaction. Aucun mécanisme d'arbitrage de planification n'est activé.
- Les nouveaux fichiers démarrent en RECEIVED. Une preuve complète
  permet de les valider. Une preuve refusée laisse le fichier dans son
  état courant et produit un événement d'audit de rejet. Un batch démarre
  en PENDING, passe à RUNNING et se termine
  en COMPLETED ou FAILED. Les dates d'exécution sont conservées.
  L'orchestrateur persiste PENDING puis RUNNING avant le résultat terminal.

V1 crée les tables communes à H2 et PostgreSQL. V2 applique les garanties
PostgreSQL. Le nombre annoncé et les positions rendent impossible l'ajout
de lignes à un import déjà commité. Un trigger différé refuse les imports
partiels en fin de transaction. Le rôle applicatif conserve SELECT et
INSERT, ainsi que l'UPDATE des seules colonnes de cycle de vie. Les
suppression et la modification du contenu importé sont interdites.
Les historiques de tentatives de batch sont conservés.

## API et conditions d'accès

| Endpoint | Accès et conditions | Résultat |
| --- | --- | --- |
| `POST /api/compensation/files` | JWT technique Switch, profil signé, clé d'idempotence et corrélation. Activation B–C en attente. | `201` avec reçu historique ou `409` en cas de conflit. |
| `POST /api/reconciliation/batches` | ADMIN actif, `Idempotency-Key`, fichier VALIDATED et un seul moteur disponible. | `202` avec le batch. `409` si fichier non validé, batch actif ou conflit de clé. `503` si moteur indisponible. |
| `GET /api/reconciliation/batches/{id}` | ADMIN actif et UUID d'un batch existant. | `200` avec son état courant ou `404`. |
| `GET /api/reconciliation/audit/events` | ADMIN actif. Filtres facultatifs et pagination. | `200` avec `items`, `offset`, `limit`, `hasMore`. |
| `GET /api/reconciliation/audit/events/{id}` | ADMIN actif et UUID d'un événement. | `200` avec le détail ou `404`. |
| `GET /actuator/health` | Contrôle de disponibilité du service. | État sans détails d'exploitation. |

Les API métier refusent les paramètres invalides en `400` et les accès
sans authentification valide en `401`. Un rôle interdit reçoit `403`.
Les routes ADMIN délèguent l'authentification au User Service et
échouent en `503` lorsqu'il est indisponible. Swagger documente les
routes avec le profil `swagger`. Le routage via un Gateway partagé
doit être vérifié avec le socle avant l'essai interservices.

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

### CFL-93 — Intégrité HTTP et validation interne

Le profil complémentaire validé par B conserve le JSON partagé et
ajoute trois en-têtes, chacun fourni une seule fois :

| En-tête | Vérification |
| --- | --- |
| `X-Switch-Checksum` | SHA-256 du corps HTTP exact, encodé en Base64 |
| `X-Switch-Signature` | HMAC-SHA256 de `timestamp + "." + rawJsonBody`, encodé en Base64 |
| `X-Switch-Timestamp` | Horodatage ISO-8601 UTC terminé par `Z`, repris tel quel dans le HMAC |

L'application authentifie le JWT, lit le corps en octets, vérifie les
deux preuves, puis désérialise le JSON. Un changement même purement
typographique exige de recalculer les preuves. Le rejeu métier continue
à être comparé sur le contenu décodé. Un rejet ne réserve aucune clé
d'idempotence et n'insère aucun fichier.

`CLEARING_HMAC_SECRET` configure la clé dédiée, indépendante du secret
JWT. C attend une valeur Base64 correspondant à au moins 32 octets.
L'encodage de la clé au provisionnement reste à vérifier avec B.
Le JWT conserve HS256, l'audience `reconciliation-service`, le rôle
`ROLE_SWITCH` et `token_type=SERVICE`. Fixer un seul `sub` exact avec B,
entre `compensation-service` et `transaction-routing-service`.

Garder `reconciliation.switch-jwt.enabled`,
`reconciliation.compensation.integrity.enabled` et
`reconciliation.compensation.integrity.http-enabled` désactivés par
défaut. Lorsque le JWT Switch est activé, l'import refuse une demande
sans profil HTTP signé. Le profil HTTP signé exige le vérificateur
configuré. Confirmer aussi avec B la fenêtre de fraîcheur, la rotation
du secret et le transport des totaux et du nombre de lignes avant
l'activation externe. Le code contrôle la forme UTC de l'horodatage
sans imposer de fenêtre temporelle non convenue.

`CompensationIntegrityDecoder` est le futur adaptateur du format B–C.
Il devra produire les octets vérifiables et lier le contenu décodé
aux octets authentifiés. Le nombre de lignes et les totaux déclarés
doivent aussi être protégés par la signature. Avant le raccordement,
faire confirmer les champs et leur emplacement, les octets couverts
par chaque preuve, la canonicalisation, l'encodage des preuves, les
totaux par devise, le fichier vide et les modalités de rotation.
Les encodages des fixtures du validateur interne sont locaux aux tests.

Le composant interne compare un SHA-256 et un HMAC-SHA-256 sur les octets
fournis par l'adaptateur. Il requiert
`reconciliation.compensation.integrity.enabled=true` et une clé dédiée
`reconciliation.compensation.integrity.secret-base64` d'au moins 32 octets
après décodage, distincte de tout secret JWT. Le profil par défaut
laisse la vérification désactivée et aucun adaptateur B–C n'est
fourni en production.

`CompensationIntegrityService.validate` vérifie les preuves, puis verrouille
le fichier et compare son identifiant, sa date métier et chaque ligne
ordonnée au contenu authentifié. Il calcule sur les lignes persistées le
nombre de lignes, les captures, les remboursements et le net
(captures − remboursements) par devise. Les agrégats internes utilisent
des centimes entiers avec `BigInteger`, même si leur somme dépasse int64.
Le validateur compare le compte et les deux totaux bruts déclarés. Le
net est dérivé de ces totaux et aucun net déclaré indépendant n'est
vérifié. Chaque doublon contribue au compte et aux totaux. Les lignes sont
conservées sans filtre temporel en attendant le traitement des opérations
tardives. Le port interne représente le fichier vide par zéro ligne et
une carte de totaux vide. La transition vers VALIDATED et son audit de
succès partagent la même transaction.
Une preuve invalide laisse le fichier RECEIVED, ce qui permet une
nouvelle tentative fiable sans autoriser de batch. Le reçu HTTP initial
reste RECEIVED lors d'un rejeu d'import. Aucune preuve, clé ou valeur
intermédiaire n'est persistée ou journalisée par ce service.

Le profil d'en-têtes ne fournit pas de nombre de lignes ni de totaux
déclarés. L'import signé reste au statut RECEIVED. Le passage à VALIDATED
reste réservé au validateur complet qui reçoit ces preuves via son port
interne. Aucun changement de schéma n'est nécessaire.
Le reçu HTTP reste `201 {"fileId": "...", "status": "RECEIVED"}` même
après validation ou rejeu identique. Aucun champ d'agrégat n'est ajouté
au reçu ou au JSON soumis. La compatibilité avec le vrai Switch reste
à vérifier en intégration une fois le format des déclarations convenu.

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
communes (V1, V3, V5 et V7). V1 à V8 sont propres à Reconciliation Service et indépendantes
des versions Flyway d'Issuer Core.

`reconciliation.business-day.cutoff` vaut `00:00` par défaut.
Une journée D se clôture à l'heure UTC configurée le jour D+1.
`reconciliation.business-day.grace-period` vaut `0s` par défaut et
peut être défini en durée Spring Boot. Ces limites sont disponibles
pour l'orchestration future. Elles ne déclenchent aucune tâche et ne
classent aucune ligne en opération tardive.

La simulation accepte explicitement les fichiers avec `entries: []`.
Le profil signé applique le checksum et la signature décrits ci-dessus.
Les totaux déclarés, les dates d'origine des opérations tardives et
la configuration effective du Bearer restent à confirmer avec B.
Le contrat partagé reste inchangé.

### CFL-94 — Journal d'audit

- V7 crée `reconciliation_audit_events` et son index chronologique. V8
  réserve au rôle `reconciliation_app` les droits SELECT et INSERT.
  Le rôle Flyway demeure propriétaire de la table. Les permissions d'un
  administrateur PostgreSQL relèvent de l'exploitation.
- Le premier import, la transition vers VALIDATED et l'admission d'un
  batch écrivent leur audit dans la même transaction que l'opération.
  Un rejeu réussi conserve le reçu ou le batch existant et n'insère pas
  de second audit de succès. Un échec d'écriture de l'audit entraîne le rollback.
- Un contrôle d'intégrité rejeté laisse le fichier dans son état initial.
  Le refus d'admission d'un batch est tracé après rollback. Les événements
  de fin et d'échec sont écrits avec la transition terminale pilotée par
  l'orchestrateur. Le moteur du binôme conserve son interface existante.
- Le journal utilise l'UUID de l'ADMIN issu du User Service ou une
  identité technique contrôlée SWITCH ou SYSTEM. Les ressources utilisent
  des UUID internes, absents lorsque la ressource n'a pas pu être identifiée.
  Les actions et motifs sont limités à des enums. Aucun corps, token, mot
  de passe, checksum, signature ou clé ne figure dans le journal.
- `ReconciliationAuditReadService` contrôle le rôle ADMIN via User Service.
  Sa lecture est paginée, filtrable par période UTC, acteur, action,
  ressource et résultat, avec tri décroissant par date et UUID. Les routes
  d'audit d'Issuer Core sont indépendantes. Reconciliation expose
  `GET /api/reconciliation/audit/events` et son détail `/{id}`,
  documentés sous le tag **Reconciliation Audit**. Envoyer le Bearer
  d'un ADMIN actif. Les réponses portent `Cache-Control: no-store`.
  La liste accepte `offset=0` et `limit=25` par défaut, avec un maximum
  de 100 éléments. `from` est inclusif et `to` exclusif. Pour avancer,
  augmenter l'offset du nombre d'éléments reçus si `hasMore` vaut true.

## Démarrer et tester

Prérequis locaux : Java 21 et Maven. Démarrer Docker pour PostgreSQL
Testcontainers. Depuis la racine :

```powershell
mvn -pl reconciliation-service spring-boot:run "-Dspring-boot.run.profiles=local,swagger" "-Dspring-boot.run.arguments=--eureka.client.enabled=false"
Invoke-RestMethod http://localhost:8083/actuator/health
```

Exécuter la commande de contrôle dans un autre terminal.
Pour essayer la lecture d'audit, ouvrir
[`/swagger-ui.html`](http://localhost:8083/swagger-ui.html), utiliser
**Authorize** avec un Bearer d'ADMIN actif, puis appeler la liste et le
détail si un UUID est disponible. En local, le User Service est attendu
à `http://localhost:8081`. Utiliser des comptes fictifs et ne conserver
les jetons ni dans la documentation ni dans les traces.

En Docker, les bases et les rôles doivent déjà être provisionnés.
Le Compose rattache Reconciliation à PostgreSQL et Eureka. Pour tester
les routes ADMIN, démarrer aussi le User Service du socle.

```powershell
docker compose config --quiet
docker compose up -d --build reconciliation-service
Invoke-RestMethod http://localhost:8083/actuator/health
```

| Variable d'environnement | Rôle |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | `local,swagger` pour H2 ou `docker` pour PostgreSQL. Ajouter `swagger` via un overlay privé en Docker si nécessaire. |
| `SERVER_PORT` | Port du service, `8083` par défaut. |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` | En Docker, base `reconciliation` et rôle `reconciliation_app`, fournis par Compose. |
| `RECONCILIATION_DB_PASSWORD` | Secret Compose injecté dans `SPRING_DATASOURCE_PASSWORD`. |
| `SPRING_FLYWAY_USER`, `RECONCILIATION_FLYWAY_PASSWORD` | Rôle `reconciliation_flyway` et secret Compose injecté dans `SPRING_FLYWAY_PASSWORD`. |
| `EUREKA_URL`, `USER_SERVICE_BASE_URL` | URL d'Eureka et URL interne de User Service en Docker. |
| `CLEARING_HMAC_SECRET` | Clé dédiée au fichier signé, séparée de tout secret JWT. À fournir uniquement pour le profil signé convenu. |
| `SPRING_APPLICATION_JSON` | Moyen de fournir au processus les propriétés exactes détaillées plus haut, dont `reconciliation.switch-jwt.*` et `reconciliation.compensation.integrity.*`. Utiliser une configuration privée pour les valeurs sensibles. |

Le Compose de base ne transmet pas automatiquement les paramètres
optionnels Switch et HMAC du shell au conteneur. Les injecter via un
overlay privé lors des essais autorisés. Garder les secrets et leurs
fichiers hors du dépôt.

```powershell
mvn -pl reconciliation-service test
mvn -pl reconciliation-service "-Dreconciliation.postgres.tests=true" "-Dapi.version=1.44" test
```

La seconde commande inclut les tests PostgreSQL 16 isolés et applique
V1 à V8. Référence à `6ad0159` : **37 tests réussis**, dont **17 PostgreSQL**,
sans échec ni test ignoré. Les essais HTTP utilisent MockMvc avec des
doubles aux frontières externes. Cette référence ne valide pas un
échange avec le véritable Switch ni un parcours via le Gateway.

## Points de raccordement pour le binôme

| Composant | Utilisation |
| --- | --- |
| `ReconciliationBatchEngine.execute(Execution)` | Fournir un bean unique. La demande contient `batchId`, `compensationFileId` (UUID interne), `fileId` (référence Switch) et `businessDate`. Exécution hors transaction d'orchestration. Retour normal après commit des résultats, exception pour signaler un échec. L'orchestrateur persiste l'état terminal et son audit. |
| `CompensationFileRepository.findByFileId` | Retrouver le fichier et son état. Réserver `findByFileIdForUpdate` aux écritures transactionnelles existantes. |
| `CompensationEntryRepository.findByFile_FileIdOrderByPositionAsc` | Consommer les tranches dans l'ordre de réception. Préserver les doublons et comparer les identifiants exacts. |
| `ReconciliationBatchRepository.findById` et `findByFile_FileIdOrderByCreatedAtDescIdDesc` | Lire l'exécution et son historique pour les écarts et les rapports. |
| `BusinessDayProperties.closesAt` et `graceEndsAt` | Obtenir les bornes UTC de la journée métier pour les traitements futurs. |
| `CompensationIntegrityDecoder` et `CompensationIntegrityService.validate` | Raccorder le format de preuve signé après accord B–C. Réutiliser la transition atomique existante. |
| `IssuerLedgerReader.read(LocalDate, String, String)` | Récupérer les écritures définitives de la journée, avec la corrélation et le `traceparent` facultatif. Une exception `Unavailable` doit faire échouer l'exécution. Seule une réponse HTTP 200 JSON `[]` autorise un rapprochement avec un ledger vide. |
| `ReconciliationAuditWriter.record` | Journaliser une future opération validée dans sa transaction, avec actions et motifs contrôlés. Les événements de fin de batch sont déjà gérés par l'orchestrateur. |

Le moteur, les appels Issuer Core, les anomalies, leurs résolutions et
les rapports relèvent du binôme. La planification automatique et la
reprise d'un batch interrompu restent à raccorder. Avec B, confirmer
l'issuer et le sujet JWT exacts, le provisionnement et la rotation des
deux secrets distincts, la fenêtre de fraîcheur, le format signé des
déclarations et les métadonnées des opérations tardives. Un essai B–C
devra vérifier les preuves sur les octets réellement transmis, le reçu
historique sur rejeu, le conflit `409` et la remise d'un fichier
VALIDATED au moteur.

## CFL-96 — Lecture du ledger d'Issuer Core

```mermaid
sequenceDiagram
    participant Engine as Moteur de rapprochement
    participant Reader as IssuerLedgerReader
    participant Issuer as Issuer Core
    participant DB as PostgreSQL issuer_core
    Engine->>Reader: businessDate, correlationId, traceparent facultatif
    Reader->>Issuer: GET /api/internal/ledger, Bearer technique
    Issuer->>Issuer: Vérifier la signature et les claims
    Issuer->>DB: Lire CAPTURE et REFUND dans la fenêtre UTC
    DB-->>Issuer: Écritures définitives dans un ordre stable
    Issuer-->>Reader: 200 et tableau JSON
    Reader-->>Engine: Écritures validées ou exception technique
```

Les deux services reçoivent la même valeur Base64 d'au moins 32 octets
via `RECONCILIATION_LEDGER_JWT_SECRET`. Utiliser un secret aléatoire
dédié, indépendant de ceux du Switch, du User Service et de la signature
de compensation. Injecter le secret dans les processus via la
configuration privée de l'environnement. Pour Docker, Compose
transmet cette variable et `ISSUER_LEDGER_BASE_URL`, qui vaut
`http://issuer-core-service:8082` par défaut. En local, l'URL par défaut
est `http://localhost:8082`. Les propriétés
`reconciliation.issuer-ledger.connect-timeout` et
`reconciliation.issuer-ledger.read-timeout` valent respectivement
`2s` et `3s`. HTTP est réservé au développement isolé. Prévoir TLS
avec validation de certificat et un accès réseau restreint hors de ce
cadre. Aucune redirection n'est suivie.

Le profil interne C proposé utilise HS256, `iss=cartati-reconciliation`,
`sub=reconciliation-service`, `aud=issuer-core-service`,
`role=ROLE_RECONCILIATION`, `token_type=SERVICE` et une validité
d'émission de 300 secondes. Confirmer ces valeurs et la rotation du
secret avec le binôme. La clé absente ou invalide ferme l'accès.
Une erreur réseau, un timeout ou un HTTP 502, 503 ou 504 permet au plus
une seconde tentative. Les autres statuts et les réponses malformées
échouent sans résultat partiel. Les règles d'orchestration n'ont pas
besoin de changer : le moteur propage l'échec et l'orchestrateur marque
le batch FAILED.

Une date valide sans mouvement retourne `200 []`. Les réponses
`404` et `409` figurent dans le brouillon de contrat. La lecture
actuelle n'a pas de scénario métier correspondant. La réponse est
bornée par une seule journée. La pagination et les performances sur
des volumes représentatifs restent à étudier avant un usage partagé.

Pour un essai isolé, démarrer les deux services sur des bases dédiées,
injecter le secret fictif, configurer l'URL de l'émetteur, puis vérifier
les endpoints de santé. Appeler le lecteur depuis un test ou le futur
moteur. Utiliser une date vide puis une date avec CAPTURE et REFUND,
et vérifier la corrélation. Couper l'émetteur et vérifier l'exception
technique. L'API documentée par Swagger requiert le JWT technique et
`X-Correlation-ID`. Le secret ne doit figurer ni dans Swagger ni dans
les arguments ou les journaux du test.

Pour vérifier les deux services avec PostgreSQL 16 Testcontainers,
exécuter depuis la racine :

```powershell
mvn -B "-Dcfl33.postgres.tests=true" "-Dreconciliation.postgres.tests=true" "-Dapi.version=1.44" test
```
