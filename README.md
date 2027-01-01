# EquipeC-BanqueEmettrice

## Issuer Core Service

Le service Spring Boot se trouve dans [`issuer-core-service`](./issuer-core-service).
Il utilise Java 21, Maven, Spring Data JPA et Flyway.

Avant de démarrer Issuer Core, fournir le BIN académique de simulation.
La configuration est obligatoire et accepte exactement huit chiffres ASCII.
Docker Compose transmet la même variable au service.

```powershell
$env:ISSUER_CARD_BIN = '95040001'
```

Le générateur produit des candidats PAN internes. Le moteur d'attribution
et le résolveur restent désactivés avec la configuration standard.

Pour les tests locaux isolés de CFL-62, préparer une base séparée en V27,
le registre de clés et le manifeste Ed25519 selon le
[guide monétique](docs/monetique-integration-guide.md#préparation-isolée-des-clés-et-du-manifeste).
Configurer `PAN_LOCAL_KEY_DIRECTORY`, `PAN_LOCAL_ENVIRONMENT`,
`PAN_LOCAL_GENERATION` et `PAN_LOCAL_TRUST_KEY` via les deux canaux de
confiance documentés. Ajouter ensuite l'overlay `compose.pan-local.yml`
à la configuration de cet environnement isolé. La résolution interne
requiert aussi `PAN_LOCAL_RESOLUTION_ENABLED=true`. L'overlay ne doit pas
être appliqué à la base de développement en V13 ni à l'environnement
partagé avant validation du socle.

Le [rattrapage HMAC manuel V28](docs/monetique-integration-guide.md#rattrapage-manuel-v28)
utilise une identité technique distincte et une base isolée. L'émission
reste suspendue pendant toute la rotation.

Depuis le dossier `issuer-core-service` :

```shell
mvn spring-boot:run
```

Le profil `local` est activé par défaut et utilise une base H2 en mémoire.
Pour lancer les tests : `mvn test`.

Pour construire l’image Docker :

```shell
docker build -t issuer-core-service ./issuer-core-service
```

Le conteneur utilise le profil `docker` et attend une base PostgreSQL. Configurez
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` et
`SPRING_DATASOURCE_PASSWORD` selon votre environnement.

## PostgreSQL et Flyway en développement

Les modules utilisent des bases H2 en mémoire en local et en test. Docker utilise
la même instance PostgreSQL 16 pour User Service, `issuer_core` et `reconciliation`.
Chaque module utilise un compte applicatif et un compte Flyway propres à sa base.
Flyway est activé sur les trois profils et Hibernate valide le schéma au démarrage.

Sur Windows avec PowerShell 5.1 ou plus récent, utilisez le même dossier et le même
projet Compose que lors de la création du volume PostgreSQL. Pour une installation
neuve, créez `.env` à partir de `.env.example`, puis renseignez les paramètres du
socle. Pour un volume existant, conservez le fichier `.env` et les paramètres
historiques. Vérifiez que PostgreSQL est sain avant de lancer le script.

```powershell
docker compose up -d postgres
docker compose ps postgres
./scripts/provision-postgres.ps1
docker compose config --quiet
mvn -B test
docker compose up -d --no-deps --build issuer-core-service reconciliation-service
```

La dernière commande suppose que les dépendances externes, dont Eureka, sont
déjà démarrées. Vérifiez ensuite `http://localhost:8082/actuator/health` et
`http://localhost:8083/actuator/health`.

Le script cible le PostgreSQL de ce projet Compose. Il vérifie les objets
historiques attendus et les propriétaires et droits des objets déjà provisionnés.
Chaque exécution sauvegarde la base historique dans un dossier privé sous
`LOCALAPPDATA` et vérifie la lisibilité de l’archive. Le script ajoute les
mots de passe générés au fichier `.env` ignoré par Git. Gardez ce fichier privé.
Les comptes existants sont conservés avec leurs mots de passe. Après une
interruption, relancez le script. Si un objet existe sans marque de
provisionnement ou avec des droits inattendus, demandez une vérification
administrative avant de poursuivre.

Le compte applicatif dispose de `CONNECT` et de `USAGE` dans sa base.
Accordez dans les futures migrations uniquement les droits nécessaires sur
les objets métier. Le compte Flyway possède le schéma `public` de sa base
et sa propre table d’historique. Chaque module charge ses propres migrations
depuis `classpath:db/migration`.

Le rôle historique est réservé à l’administration après la bascule décrite
ci-dessous. H2 reste adapté aux tests de démarrage.
Les futurs tests de concurrence financière utiliseront PostgreSQL 16 avec
Testcontainers pour exercer les transactions, les verrous et les contraintes du
moteur de déploiement.

### Tests CFL-33 et future transaction de dépôt

`mvn -B -pl issuer-core-service test` exécute les tests unitaires, MockMvc et
H2. Pour inclure les scénarios PostgreSQL, démarrer Docker et ajouter
`-Dcfl33.postgres.tests=true`. Testcontainers crée son propre PostgreSQL 16
avec des identifiants temporaires et des données en mémoire. Les tests
ignorent les URL JDBC de développement, y compris pour Flyway.

Sous Docker Desktop, si Testcontainers sélectionne le mauvais moteur,
récupérer l'adresse du contexte Docker actif avant de lancer Maven. Avec
Docker Engine 29 et Testcontainers 1.21.3, sélectionner aussi une version
d'API prise en charge par le moteur.

```powershell
$env:DOCKER_HOST = docker context inspect --format '{{.Endpoints.docker.Host}}'
mvn -B -pl issuer-core-service "-Dcfl33.postgres.tests=true" "-Dapi.version=1.44" test
```

`IdempotencyService.execute` ouvre actuellement une transaction
`REQUIRES_NEW`. Un appel depuis une transaction de dépôt déjà ouverte
pourrait donc valider ses écritures avant une éventuelle annulation de la
transaction appelante. Lors de l’implémentation de `Deposit`, placer le
mouvement, la mise à jour du solde, l’écriture du ledger et le résultat
d’idempotence dans une même transaction. La relecture après un conflit peut
utiliser une nouvelle transaction une fois la tentative perdante annulée.

### Verrouillage des sources de financement

`FundingSourceRepository.findById(UUID)` convient aux lectures ordinaires.
Pour modifier les soldes, le service financier ouvre une transaction Spring
en écriture sous `READ COMMITTED` et utilise `findByIdForUpdate(UUID)` comme
premier accès à cette source dans le contexte de persistance. La méthode exige
une transaction existante. Elle refuse un contexte qui contient déjà la source
ou un proxy de celle-ci, afin de préserver les modifications locales et
d'éviter une lecture obsolète.

Le repository exécute un `SELECT id FROM funding_sources WHERE id = ? FOR UPDATE`
avant le chargement polymorphe JPA. Les deux opérations utilisent la même
session Hibernate et la même connexion transactionnelle. Le chargement
intervient après l'attente éventuelle du verrou et contourne le cache partagé.
Le repository ne rafraîchit ni ne détache les entités déjà gérées. Une
transaction qui détient déjà la source verrouillée poursuit le travail avec
l'instance qu'elle a obtenue au premier appel.

La lecture verrouillée, la validation des règles métier, la mutation et la
persistance des effets financiers doivent appartenir à cette même transaction.
Un résultat vide ne verrouille aucune ligne. Le verrou est libéré à la fin de la
transaction. Le champ `@Version` reste une protection complémentaire contre les
mises à jour sur une version périmée.

Le repository expose uniquement les deux méthodes de recherche. Le rôle
`issuer_core_app` dispose des droits `SELECT`, `INSERT` et `UPDATE` sur
`funding_sources`.

Les écritures métier passent par l'agrégat pour valider les montants et les
transitions. En SQL direct, PostgreSQL arrondit les valeurs affectées à
`NUMERIC(19,2)` avant que les contraintes vérifient les soldes stockés.
Les contraintes sur le statut et les soldes vérifient l'état final de la ligne.
Un `UPDATE` direct peut donc contourner une transition, y compris
l'irréversibilité de la clôture.

Les tests de CFL-35 couvrent les vérifications suivantes sur PostgreSQL isolé.

1. Persister un `BankAccount` avec le rôle applicatif, vider le contexte JPA
   puis relire via `FundingSourceRepository`. Vérifier le type concret, la clé
   commune aux deux tables, les soldes et l'incrément de `version` après mutation.
2. Inspecter le SQL Hibernate pour `findByIdForUpdate` sur ce compte et vérifier
   que la ligne racine est verrouillée. Avec `JOINED`, la requête polymorphe peut
   contenir des jointures externes dont PostgreSQL refuse de verrouiller le
   côté nullable.
3. Utiliser deux transactions sur deux connexions pour vérifier l'attente,
   la relecture du solde après le commit et le refus d'une réservation qui
   dépasserait le disponible. Vérifier aussi la libération du verrou après
   rollback et le refus d'une écriture sur version périmée.
4. Vérifier les droits du rôle applicatif sur la table racine et la table
   `BankAccount`. Confirmer la persistance avec les droits minimaux et le refus
   des suppressions sur les deux tables.

### Comptes bancaires CFL-35

`BankAccount` partage sa clé primaire avec `FundingSource`. Flyway prépare
la séquence `bank_account_number_seq` de 1 à 999999999999, sans cycle.
`BankAccountNumberGenerator` utilise `nextval` et produit un numéro au format
`CPT-` suivi de douze chiffres. Les trous après rollback sont acceptés.
L'épuisement de la séquence fait échouer la génération. La contrainte unique
sur `account_number` reste la garantie finale en base.

`BankAccountRepository` permet la recherche par UUID, numéro et titulaire,
ainsi que l'enregistrement. La recherche par titulaire accepte une pagination
interne et applique un ordre stable par date d'ouverture décroissante puis UUID.
Le contrat HTTP expose actuellement un tableau et le futur service devra
vérifier les habilitations et la propriété du compte.

La clôture métier exige un agent et une date. Le statut réside dans
`funding_sources` et les informations de clôture dans `bank_accounts`. Les
contraintes SQL locales vérifient notamment les soldes de la racine ainsi que
la paire et la chronologie des champs de clôture dans la table fille. Le service
devra persister les deux lignes dans une seule transaction et passer par le
domaine pour préserver leur cohérence. Le futur contrôle des cartes encore
utilisables ou réactivables se fera avant la clôture, dès que les entités carte
seront disponibles.

Le contrat interne représente encore `clientId` par une chaîne générique et
illustre l'ouverture par `CLIENT001`. Le domaine utilise l'UUID du User Service
et le futur service exigera une identité `VERIFIED`. La route de clôture impose
également l'absence d'opération en cours et laisse les remboursements tardifs
ouverts. Le contrôle des opérations en cours relève du futur service. Les
remboursements tardifs sur compte clôturé sont hors du périmètre académique
actuel. Ces écarts seront traités avant l'exposition des routes.

### API HTTP des comptes CFL-35

| Route | Rôle | Succès |
|---|---|---|
| `POST /api/accounts` | AGENT | `201`, compte initial |
| `GET /api/accounts/me` | CLIENT | `200`, tableau |
| `GET /api/accounts?clientId=…` | AGENT | `200`, tableau |
| `GET /api/accounts/{id}` | AGENT ou CLIENT propriétaire | `200`, compte |
| `GET /api/accounts/{id}/balance` | AGENT ou CLIENT propriétaire | `200`, solde |
| `PATCH /api/accounts/{id}/block` | AGENT | `200`, compte et statut historique `BLOCKED` |
| `PATCH /api/accounts/{id}/unblock` | AGENT | `200`, compte et statut historique `ACTIVE` |
| `POST /api/accounts/{id}/deposits` | AGENT | `201`, dépôt simulé ou résultat historique |

Les routes utilisent le Bearer délégué au User Service. Le POST attend un
`clientId` UUID, `currency` égale à `MAD` et une occurrence d'`Idempotency-Key`
de 16 à 128 caractères. Le rejeu restitue les données d'ouverture et le
statut `201`. Les montants de réponse sont des entiers en centimes. Un compte
absent ou hors périmètre pour un CLIENT donne la même réponse `404 ACCOUNT_NOT_FOUND`.

Le brouillon OpenAPI conserve l'exemple `CLIENT001`, une devise générique et
un `409` pour les GET. Les réponses `406`, `415` et le `500` générique sont
traités par le service. Leur documentation reste à coordonner. Le routage et
la propagation des en-têtes restent à vérifier avec le Gateway. En cas de
refus avant le contrôleur, l'audit utilise l'UUID du chemin ou du paramètre
lorsqu'il est valide, sinon l'UUID de l'acteur comme périmètre de la tentative.
Un POST refusé avant le contrôleur est audité sans consommer son corps.

### Swagger UI en développement

Swagger est désactivé par défaut. Pour l'activer, ajouter le profil Spring
`swagger` au profil d'environnement d'Issuer Core.

| Environnement | `SPRING_PROFILES_ACTIVE` | Base |
|---|---|---|
| Développement local | `local,swagger` | H2 en mémoire |
| Développement Docker | `docker,swagger` | PostgreSQL |

Utiliser un seul profil de base de données. Le profil `swagger` configure
uniquement la documentation. Le Compose actuel conserve `docker`. Pour
une future exécution Docker avec Swagger, fournir `docker,swagger` comme
valeur de `SPRING_PROFILES_ACTIVE` au service Issuer Core.

Ouvrir <http://localhost:8082/swagger-ui.html> si Issuer Core est accessible
sur ce port. Le document est disponible sur `/v3/api-docs` en JSON et sur
`/v3/api-docs.yaml` en YAML.

Pour essayer une opération métier, utiliser **Authorize** et coller le jeton
de test fourni par le User Service, sans le préfixe `Bearer`. Swagger UI
l'ajoute à l'en-tête et ne persiste pas le jeton. Les contrôles de rôle et de
propriété habituels s'appliquent. Pour ouvrir un compte, renseigner l'UUID
d'un client de test actif et vérifié, la devise `MAD` et une seule clé
`Idempotency-Key` de 16 à 128 caractères. Réutiliser la même clé et le même
corps pour vérifier le rejeu.

La documentation générée couvre les opérations de compte du tableau
ci-dessus et le GET d'identité pour AGENT. Le PUT d'identité apparaît lorsque
`issuer.identity.put-enabled=true`. La propriété vaut `false` par défaut
et le Compose de développement l'active explicitement pour Issuer Core.
Le PUT exige un Bearer AGENT, l'UUID d'un CLIENT, un statut `VERIFIED` ou
`REJECTED` et une occurrence d'`Idempotency-Key` de 16 à 128 caractères.
Seuls les succès sont mémorisés pour rejeu.
La clôture du compte reste hors exposition. La route de clôture des
cartes requiert un AGENT et un contrôle monétique par carte. Pour PREPAID,
elle restitue le solde de la provision active sans réservations et
journalise un débit CLOSURE si le montant est positif.
Sans adaptateur de contrôle, une nouvelle clôture retourne 503.
Le dépôt attend un montant entier en
centimes, la devise MAD, un `operationId` et une `Idempotency-Key`.
Les PATCH exigent un motif
contrôlé et une clé d'idempotence. Un rejeu valide conserve le résultat
historique même après une transition ultérieure.
Le contrat interne reste la référence des décisions interéquipes.

| Sujet | Brouillon interne | Documentation générée |
|---|---|---|
| Identifiants | Chaînes génériques, exemple `CLIENT001` | UUID stricts, exemples fictifs |
| Devise et montants | Devise sur trois caractères, montants `int64` | MAD uniquement, entiers `int64` en centimes |
| En-tête d'ouverture | Clé requise de 16 à 128 caractères | Même contrainte, une seule occurrence |
| Erreurs de lecture | `409` sur les GET et `404` sur `/me` | Aucun de ces conflits de lecture, liste vide sur `/me` |
| Négociation et erreurs internes | `406`, `415` et `500` absents de ces opérations | `406` et `500` documentés, `415` sur le POST |
| Présentation | Tags français et schémas de contrat | Tags `Identity Verification` et `Bank Accounts`, noms des DTO Java, mêmes champs métier |

### Audit métier des comptes

Le futur appelant écrit un succès dans le callback exécuté à la première
utilisation de la clé d'idempotence. Mutation, événement de succès et résultat
idempotent appartiennent à la transaction physique ouverte par
`IdempotencyService.execute`. Le writer exige cette transaction. Une erreur
d'insertion annule l'opération. Un rejeu restitue le résultat sans réexécuter
le callback.

Le futur appelant enregistre un refus ou un échec après le rollback, tant que
le principal authentifié est encore disponible. L'écriture utilise une
transaction distincte. Une ouverture refusée ou échouée cible l'UUID du
client avec le type `CLIENT`. Si l'audit est indisponible, cette écriture
retourne `false` et émet un avertissement constant. Le service conserve l'erreur
métier d'origine. La tentative peut alors manquer dans le journal. Les requêtes
non authentifiées relèvent des journaux de sécurité.

Le rôle applicatif dispose de `SELECT` et `INSERT` sur `audit_events`. Les
projections pour ADMIN exposent uniquement les champs d'audit, sans jointure
vers les soldes. L'ordre est décroissant par date puis UUID, avec au plus
100 résultats par appel et une borne temporelle haute exclusive.
`GET /api/audit/events` et `GET /api/audit/events/{id}` sont réservés à ADMIN.
La liste renvoie 25 éléments par défaut et expose `hasMore`. Les deux réponses
utilisent `Cache-Control: no-store`. Les accès sont tracés dans le logger
`security.audit-access` sans recopier les événements ni les filtres.
Voir le [dossier de transmission](docs/transmission-personne-1.md).

Le `transactionId` est une référence de corrélation interne de confiance,
fournie à l'audit uniquement après validation du flux métier. Sa valeur est
conservée à l'identique, dans une limite technique de 128 caractères et sans
caractères de contrôle. Le contrat interéquipes devra confirmer cette limite
avant le raccordement monétique. Les motifs d'audit sont des codes internes.

## Reconciliation Service

Le lecteur interne du ledger appelle Issuer Core avec une identité JWT
technique dédiée. Configurer `RECONCILIATION_LEDGER_JWT_SECRET` dans les
deux services pour un essai isolé. Le
[guide Reconciliation](./docs/reconciliation-foundations.md#cfl-96--lecture-du-ledger-dissuer-core)
décrit le profil, les paramètres Docker et la conduite en cas d'échec.

Le [guide de transmission Reconciliation](./docs/reconciliation-foundations.md)
décrit les API, la configuration, les règles métier et les interfaces à
raccorder au moteur. Le service écoute par défaut sur le port `8083`.

Depuis la racine, démarrer une instance locale H2 avec Swagger :

```powershell
mvn -pl reconciliation-service spring-boot:run "-Dspring-boot.run.profiles=local,swagger" "-Dspring-boot.run.arguments=--eureka.client.enabled=false"
Invoke-RestMethod http://localhost:8083/actuator/health
```

[Swagger UI](http://localhost:8083/swagger-ui.html) et
[`/v3/api-docs`](http://localhost:8083/v3/api-docs) sont disponibles avec
le profil `swagger`. La consultation d'audit et des batches exige un
Bearer d'ADMIN actif et un User Service accessible. L'import Switch est
désactivé par défaut. Le lancement d'un batch exige un fichier validé
et un moteur raccordé.

En Docker, utiliser le profil `docker` et la base provisionnée
`reconciliation` avec ses rôles applicatif et Flyway distincts.
Les détails de configuration et les commandes de démarrage figurent
dans le guide. Pour exécuter la suite isolée avec Docker et Java 21 :

```powershell
mvn -pl reconciliation-service "-Dreconciliation.postgres.tests=true" "-Dapi.version=1.44" test
```

Dernière référence sur les sources CFL-93 à `6ad0159`, **37 tests réussis**,
dont **17 sur PostgreSQL 16 Testcontainers**, sans échec ni test ignoré.

### User Service et isolation des trois bases

Dans ce dépôt, PostgreSQL conserve ses paramètres d'administration historiques.
User Service utilise `user_service_app` pour son pool JDBC et
`user_service_flyway` pour les migrations. Le second rôle possède les tables
gérées par Flyway. Le premier reçoit `SELECT`, `INSERT` et `UPDATE` sur
`public.users`. Les futures tables et séquences demandent une revue des droits
avant déploiement. L'accès au catalogue d'historique reste réservé à Flyway.

Pour un volume existant, conservez la version exacte de l'image déployée et
relevez les propriétaires, ACL et versions Flyway avant la bascule. Activez
un créneau de maintenance pour User Service. Depuis la racine :

```powershell
./scripts/provision-postgres.ps1 -Action PrepareUserService
docker compose config --quiet
docker compose up -d --no-deps --pull never user-service
```

Le script sauvegarde la base historique hors dépôt avant les mises à jour.
Testez ensuite une connexion réelle puis `GET /api/users/me` avec le jeton
obtenu. Si le compte impose un changement de mot de passe, vérifiez le refus
`PASSWORD_CHANGE_REQUIRED` sur `/api/users/me` et poursuivez le test complet
avec un compte synthétique dans un environnement isolé. Gardez le mot de passe,
la réponse et le jeton hors des journaux.
Vérifiez que l'image reste identique, que Flyway conserve les versions déjà
appliquées et que PostgreSQL observe des sessions `user_service_app`.
Seulement après ces contrôles :

```powershell
./scripts/provision-postgres.ps1 -Action SealUserService -AuthenticationVerified
```

Contrôlez ensuite les connexions sur les trois bases. Chaque rôle de service
ou de migration accède à sa propre base et reçoit un refus sur les deux
autres. L'administrateur PostgreSQL conserve l'accès de maintenance.

Pour un volume neuf, démarrez PostgreSQL, lancez le provisionnement d'équipe C,
puis préparez les rôles User Service. Démarrez User Service une première fois
en mode amorçage avec le rôle Flyway, sur un environnement isolé sans trafic
Gateway. Une fois les migrations et l'initialisation terminées, arrêtez ce
conteneur, rejouez la préparation pour accorder les droits applicatifs sur
`users`, puis lancez User Service avec le Compose normal.

```powershell
docker compose up -d postgres
# Attendre que PostgreSQL soit sain.
./scripts/provision-postgres.ps1
./scripts/provision-postgres.ps1 -Action PrepareUserService
docker compose -f docker-compose.yml -f scripts/user-service-bootstrap.yml up -d --no-deps --pull never user-service
# Vérifier les migrations et l'initialisation de User Service.
docker compose stop user-service
./scripts/provision-postgres.ps1 -Action PrepareUserService
docker compose up -d --no-deps --pull never user-service
```

Pendant un retour arrière, recréez uniquement User Service avec l'image et les
paramètres JDBC précédents via un fichier Compose de surcharge privé. Le rôle
administratif reste autorisé à se connecter. Rétablissez ensuite les propriétaires
et ACL relevés avant la bascule si un retour complet est nécessaire. Rétablissez
`CONNECT` à `PUBLIC` uniquement si le retour complet doit restaurer cet accès.
En cas de migration imprévue, examinez son effet et l'historique avant toute
correction. Le volume et la sauvegarde restent disponibles.


Pour une integration des trois equipes sur une instance partagee, utiliser un
seul projet responsable de la creation des bases et des roles. Chaque equipe
documente ses bases et ses comptes, et le socle conserve ses propres variables
d authentification. Avant de raccorder un autre projet a cette instance,
inventorier les comptes a autoriser explicitement et verifier les connexions
interdites. Les roles PostgreSQL sont globaux a l instance : ne reprenez pas un
nom de role preexistant sans verifier a quel service il appartient.
