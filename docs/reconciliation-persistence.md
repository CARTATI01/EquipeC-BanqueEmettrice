# CFL-99 — Persistance des résultats de rapprochement

Le modèle validé pour CFL-99 prolonge les
[fondations](reconciliation-foundations.md) et les [règles CFL-98](reconciliation-business-rules.md).
Elle concerne uniquement la base `reconciliation`.

## Modèle de données

```mermaid
classDiagram
    CompensationFile "1" <-- "*" ReconciliationBatch
    CompensationFile "1" <-- "*" CompensationEntry
    ReconciliationBatch "1" <-- "*" ReconciliationResult
    CompensationEntry "0..1" <-- "*" ReconciliationResult
    ReconciliationResult "1" <-- "*" Discrepancy
    ReconciliationBatch "1" <-- "*" ReconciliationReport
```

| Objet | Contenu et contraintes |
|---|---|
| ReconciliationResult | Une occurrence du batch, avec au moins une source. La ligne B est liée par son UUID et doit appartenir au fichier du batch. Pour C, conserver les données nécessaires à la comparaison sans relation JPA avec Issuer Core. Une paire conforme exige les deux côtés. |
| Discrepancy | Un motif par résultat et par type d’écart. Plusieurs motifs peuvent expliquer une même divergence. Conserver le constat initial et l’instant UTC. Reprendre les huit codes et quatre états du contrat interne. La résolution administrative reste hors périmètre. |
| ReconciliationReport | Une ligne par batch et devise. Conserver les quatre montants bruts et les deux compteurs. Calculer les nets et la différence à partir des bruts pour éviter des valeurs contradictoires. Les modalités de restitution multidevise restent à valider. |

Une même ligne B ne peut figurer deux fois dans le même batch. Deux lignes
B de même `operationId` restent distinctes grâce à leurs UUID. Une nouvelle
exécution peut réutiliser ces lignes sans modifier les résultats précédents.
L’absence d’un côté ne doit jamais être représentée par un montant nul fictif.

**Identité côté C.** Le contrat `ReconciliationLedgerEntry` ne fournit pas
d’UUID d’écriture. Le journal garantit l’unicité par source, type et opération,
mais `fundingSourceId` est facultatif dans le contrat. Le modèle refuse
donc un instantané C sans cette référence. La clé d’unicité est
`(batch_id, funding_source_id, entry_type, operation_id)`.
Confirmer cette exigence lors du raccordement à Issuer Core.

## Persistance et droits

La [migration V9](../reconciliation-service/src/main/resources/db/migration/V9__store_reconciliation_results.sql)
ajoute les trois tables et deux contraintes uniques sur les couples
`(id, file_pk)` existants. Les clés étrangères composites empêchent
de relier un résultat à une ligne d’un autre fichier.

- `reconciliation_results` conserve le lien vers B et un `LedgerSnapshot`
  embarqué pour C. Les références C sont externes. Une ligne C absente
  laisse toutes les colonnes de l’instantané à NULL. Le moteur fournit
  le classement. Une paire déclarée conforme doit coïncider sur les deux
  identifiants, le montant, le type et la devise.
- `reconciliation_discrepancies` accepte plusieurs motifs distincts par
  résultat en écart. La clé étrangère sur le couple résultat et indicateur
  de conformité interdit un constat sur une paire conforme. L’opération,
  la transaction et les montants sont consultables via le résultat.
- `reconciliation_reports` conserve les bruts en centimes `NUMERIC(38,0)`
  afin que le cumul puisse dépasser int64. Les valeurs monétaires Java
  sont des `BigDecimal` en unités, converties en centimes sans arrondi.
  Les écritures individuelles restent limitées à int64 en centimes.
  La projection CFL-103 vérifie les limites int64 de chaque montant,
  y compris la différence des nets.

La [migration V10](../reconciliation-service/src/main/resources/db/postgresql/V10__protect_reconciliation_results.sql)
accorde initialement SELECT et INSERT à `reconciliation_app`. PostgreSQL
contrôle également les paires conformes lors de l’insertion.

## CFL-102 — Consultation et clôture administrative

Sous le profil Swagger, les deux routes exigent un ADMIN actif vérifié
par le User Service. Ne jamais saisir de donnée bancaire, personnelle
ou d’authentification dans la justification.

- `GET /api/reconciliation/batches/{id}/discrepancies` renvoie un tableau
  trié par UUID, vide si le batch existe sans écart. Sans ligne B ou C,
  le montant absent et la différence sont omis. Si les devises diffèrent,
  ne pas déduire une devise commune ni soustraire les montants.
- `POST /api/reconciliation/discrepancies/{id}/resolution` exige un en-tête
  `Idempotency-Key` unique de 16 à 128 caractères et un corps tel que
  `{"comment":"Montant confirmé après contrôle du justificatif"}`.
  Après vérification, le service verrouille le constat, enregistre la
  preuve et clôture l’écart dans une transaction unique. Une réponse 200
  restitue l’écart sans commentaire ni identité de l’ADMIN. Une demande
  invalide donne 400, une identité absente 401, un rôle interdit 403, une
  ressource absente 404, un conflit 409 et une indisponibilité 503.

V11 crée `discrepancy_resolutions`. Le service d’audit y conserve une
preuve par écart avec UUID de l’ADMIN, instant UTC, justification et
empreintes SHA-256. La clé est indexée par acteur et par empreinte.
Le contenu canonique autorisé est l’UUID de l’écart, un saut de ligne
et le commentaire exact en UTF-8, avec un préfixe de version distinct
pour chaque empreinte. Aucun jeton ni en-tête brut n’est conservé.
Le rejeu reconstitue le DTO initial depuis le constat immuable, ses
sources et son statut terminal. Toute autre tentative de clôture échoue.

V12 réserve la modification à la colonne de statut, exige une preuve
pour passer de DETECTED à RESOLVED et vérifie la clôture au commit.
Le compte applicatif ne peut ni modifier ni effacer la preuve et ne
peut pas relire le commentaire. L’API d’audit CFL-94 conserve son contrat
limité aux fichiers et aux batchs. Les preuves restent internes.

Les repositories exposent la lecture par UUID, les résultats et écarts
paginés par batch et le rapport par batch et devise. Depuis CFL-103,
`ReconciliationClassification` persiste résultats, écarts et rapports
dans une même transaction. Les règles de consultation sont décrites dans
les [règles métier](reconciliation-business-rules.md).

## Vérifications

Depuis la racine du dépôt, avec Docker actif, exécuter dans PowerShell

```powershell
mvn -B -pl reconciliation-service "-Dapi.version=1.44" "-Dreconciliation.postgres.tests=true" test
```

- Persister puis relire une paire, une ligne B seule et une écriture C seule.
- Rejeter une ligne d’un autre fichier, un résultat sans source et les
  doublons techniques. Conserver les doublons métier provenant du fichier.
- Vérifier l’exactitude des centimes, les nets négatifs et les limites
  numériques sans arrondi.
- Tester les contraintes PostgreSQL avec le rôle applicatif, y compris le
  rejet des modifications et suppressions des constats historiques.
- Vérifier qu’une transaction annulée ne publie aucun résultat partiel.
- Démarrer Hibernate en validation après les migrations Flyway et rejouer
  les tests de non-régression du microservice.
