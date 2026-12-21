# EquipeC-BanqueEmettrice

## Issuer Core Service

Le service Spring Boot se trouve dans [`issuer-core-service`](./issuer-core-service).
Il utilise Java 21, Maven, Spring Data JPA et Flyway.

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
en écriture et utilise `findByIdForUpdate(UUID)` comme première lecture de
la source. La méthode exige une transaction existante et demande un verrou
`PESSIMISTIC_WRITE`.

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

Les recherches actuelles sur H2 et PostgreSQL utilisent un UUID absent.
Quatre vérifications sont obligatoires en CFL-35 sur PostgreSQL isolé.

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

## Reconciliation Service

Le service de rapprochement se trouve dans [`reconciliation-service`](./reconciliation-service).
Il utilise les mêmes commandes Maven et le même fonctionnement par profils :
H2 en profil `local`, PostgreSQL en profil `docker`.

Depuis le dossier `reconciliation-service` :

```shell
mvn spring-boot:run
mvn test
```

Pour construire l’image Docker :

```shell
docker build -t reconciliation-service ./reconciliation-service
```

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
