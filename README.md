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