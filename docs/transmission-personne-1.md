# CARTATI — Transmission Équipe C, personne 1

Branche : `feat/CFL-31-banking-domain`. Base Git relevée : `84ac325`.
Dernière migration relevée : V44. Les migrations existent dans les emplacements Flyway
communs et PostgreSQL. V44 limite les droits de la remise de carte.
La référence avant consultation d'audit était de 405 tests, dont 141 sur PostgreSQL 16.
La suite finale Issuer Core a exécuté 407 tests, dont 141 sur PostgreSQL 16
Testcontainers. Aucun échec, aucune erreur et aucun test ignoré.
Le test de démarrage existant de Reconciliation a également réussi.
La validation YAML stricte du contrat interne a relevé 36 operationId,
sans doublon ni référence interne non résolue. `git diff --check` est propre.

## Suivi

- Inventaire réalisé sur la branche existante. Le working tree contient
  plusieurs lots locaux, notamment des migrations et classes encore non suivies.
- Consultation ADMIN implémentée. Contrat interne et Swagger synchronisés.
- Fonds, cartes et sécurité revus par lecture des points d'entrée et des tests.
  Les dépendances encore ouvertes figurent ci-dessous.
- Remise et JWE restent désactivés. Validation réelle User Service et A–B–C à planifier.
- Découpage des commits préparé. Aucun fichier indexé ni commit créé.

## Architecture et modèle

Issuer Core utilise Java 21, Spring Boot, JPA et Flyway avec Hibernate validate.
PostgreSQL héberge les bases séparées du socle, d'Issuer Core et de Reconciliation.
Le rôle Flyway porte le DDL et le rôle applicatif est limité aux besoins métier.
Les utilisateurs sont référencés par UUID. User Service contrôle le Bearer.
Swagger est conditionné par le profil `swagger`, indépendant de H2 et PostgreSQL.

- `IdentityVerification` est rattachée à un UUID CLIENT, avec unicité et version.
- `FundingSource` est la racine JOINED de `BankAccount` et `PrepaidBalance`.
  Les soldes sont en MAD, en BigDecimal exact. Disponible = comptable − réservé.
- `Deposit`, `LedgerEntry` et `AuditEvent` conservent des événements métier.
  `IdempotencyRecord` mémorise les résultats autorisés à être rejoués.
- `Card` représente CLASSIC, PREPAID et VIRTUAL. Les cartes CLASSIC et VIRTUAL
  pointent vers un compte. PREPAID pointe vers une provision. Les barèmes de
  `CardLimitPolicy` sont versionnés et distincts des consommations et budgets.
- La protection PAN, les empreintes HMAC, la liaison de clé CVV, les traces
  d'opposition et de clôture, et les demandes de remise ont leur propre persistance.

Le diagramme V2 disponible localement est une référence historique. Les composants
transversaux, les traces append-only, les tables de clés et de remise et le
catalogue versionné doivent figurer dans la prochaine révision.
La lecture du texte du DOCX V2 confirme FundingSource, BankAccount,
CardLimitPolicy et LedgerEntry. AuditEvent, IdempotencyRecord et
CardRevealRequest n'y figurent pas comme texte extractible. Le diagramme
ci-dessous représente le modèle observé dans le code.

```mermaid
classDiagram
FundingSource <|-- BankAccount
FundingSource <|-- PrepaidBalance
Card <|-- ClassicCard
Card <|-- PrepaidCard
Card <|-- VirtualCard
ClassicCard --> BankAccount
VirtualCard --> BankAccount
PrepaidCard --> PrepaidBalance
Card --> CardLimitPolicy
LedgerEntry --> FundingSource
Deposit --> BankAccount
CardRevealRequest --> Card
```

## API et disponibilité

Estimations par fonctionnalité sur le périmètre personne 1. Un résultat de
tests isolés couvre le code local. Les pourcentages des parcours conditionnels
réservent une part au raccordement ou à l'essai de bout en bout.

| Module | Estimation | Reste vérifiable |
| --- | ---: | --- |
| IdentityVerification | 90 % | Essai AGENT et cible CLIENT avec le socle réel |
| FundingSource, LedgerEntry, Idempotency | 100 % | Raccordement des flux du binôme |
| BankAccount | 85 % | Clôture HTTP et contrôle des opérations en attente |
| Deposit | 100 % | Aucun écart bloquant relevé sur le périmètre isolé |
| Card, ClassicCard, PrepaidCard, VirtualCard, PrepaidBalance | 90 % | Essai de l'émission avec configuration cryptographique de l'environnement cible |
| Recharge et CardOpposition | 100 % | Essais intégrés du parcours bancaire |
| CardClosure | 80 % | Fournisseur des opérations non finalisées |
| CardLimitPolicy | 100 % | Catalogue en lecture seule. LimitUsage relève du binôme |
| AuditEvent | 100 % | Acheminement du journal de sécurité dans l'environnement cible |
| PAN et CVV | 90 % | Garde des clés et limitation des tentatives côté autorisation |
| Remise sécurisée | 80 % | Socle, TLS, essai réel et masquage frontend |
| JWE | 75 % | Contrats A–B–C, authentification du Switch et interopérabilité réelle |

| Méthode et chemin | État |
| --- | --- |
| GET /api/clients/{id}/identity | AGENT |
| PUT /api/clients/{id}/identity | AGENT, flag `issuer.identity.put-enabled` |
| POST /api/accounts | AGENT |
| GET /api/accounts, /api/accounts/me | AGENT et CLIENT respectivement |
| GET /api/accounts/{id}, /api/accounts/{id}/balance, /api/accounts/{id}/operations | AGENT, CLIENT propriétaire |
| POST /api/accounts/{id}/deposits | AGENT |
| PATCH /api/accounts/{id}/block, /api/accounts/{id}/unblock | AGENT |
| POST /api/accounts/{id}/closure | Service interne, exposition à terminer après contrôle monétique réel |
| POST /api/cards/classic, /api/cards/prepaid | AGENT, crypto carte configurée |
| POST /api/cards/virtual | CLIENT, crypto carte configurée |
| GET /api/cards, /api/cards/me | AGENT et CLIENT respectivement |
| GET /api/cards/{id}, /api/cards/{id}/prepaid-balance | AGENT, CLIENT propriétaire |
| POST /api/cards/{id}/recharges | AGENT |
| POST /api/cards/{id}/block | AGENT, CLIENT propriétaire, opposition définitive |
| POST /api/cards/{id}/closure | AGENT, 503 si contrôle des opérations en attente indisponible |
| POST /api/cards/{id}/sensitive-details/requests, /api/cards/{id}/sensitive-details/requests/{requestId}/consume | CLIENT propriétaire, désactivés par défaut |
| GET /api/cards/{id}/limits | Contrat présent, lecture des consommations dépend de LimitUsage |
| PUT /api/cards/{id}/limits | Brouillon contradictoire avec l'immuabilité des plafonds |
| GET /api/cards/{id}/operations, /api/transactions/me | Moteur monétique à raccorder |
| GET /api/card-encryption-keys/current | Publication désactivée par défaut, JWT du Switch requis. Voir le [guide d’intégration](monetique-integration-guide.md). |
| GET /api/audit/events, /api/audit/events/{id} | ADMIN, lecture seule, no-store |
| GET /actuator/health | Sonde |
| GET /swagger-ui.html, /swagger-ui/**, /v3/api-docs, /v3/api-docs.yaml, /v3/api-docs/swagger-config | Profil swagger |
| Routes interbancaires, ledger interne et rapprochement du brouillon | Hors livraison personne 1 |

## Handoff monétique

Acquérir `FundingSourceRepository.findByIdForUpdate` dans une transaction
d'écriture READ COMMITTED avant tout chargement polymorphe et garder le verrou
jusqu'au commit. Le verrouillage relit la source après acquisition. Respecter la
précondition d'absence de source déjà chargée dans le contexte. Une réservation et
sa libération ne créent pas d'écriture financière. Les mutations du solde
passent par la racine, et une carte opposée ou clôturée reste inutilisable.
Les politiques de carte et le budget virtuel sont distincts du futur compteur.

`LedgerEntryService.record` exige la transaction de l'appelant. CAPTURE et
REFUND utilisent le transactionId d'origine. REFUND référence la capture et
contrôle le cumul. Inscrire journal, effets métier, audit de succès et
idempotence dans la même transaction. Pour une transaction détenue par
l'appelant, étudier `IdempotencyService.executeSerializedInCurrentTransaction`
et conserver le même ordre de verrous. Les écritures d'échec permises sont
enregistrées après rollback. Aucun rejeu ne doit produire une deuxième
réservation, écriture financière ou réussite auditée.

Réutiliser `PanCardResolver.resolve`, `CardVerificationService.verify` et
`JweDecryptionService.verifyCard`. Vérifier les états et l'expiration
sous le verrou approprié. Consulter le [guide](monetique-integration-guide.md)
pour les paramètres et limites de la cryptographie.

Le binôme reste responsable de PaymentTransaction, FundReservation, LimitUsage,
autorisation, OTP, réservation et libération, capture, remboursement, consommation
des cartes virtuelles à usage unique, consultation des consommations, historique
par carte et rejeu des paiements. Il fournit
`PendingOperationClosureCheck` et `CardPendingOperationCheck`.
Le contrôle des cartes liées existe. Le contrôle des opérations en attente
reste obligatoire.

## Sécurité et intégration

PAN au repos : AES-256-GCM, allocation durable de nonce et empreintes HMAC-SHA-256.
Les clés AES, HMAC, CVV, RSA/JWE et JWT ont des usages séparés. Le CVV est
calculé et ne figure dans aucun stockage. Pour la remise, le nouveau login est
validé par User Service, la demande expire en deux minutes et la consommation
est unique. Trois tentatives au plus par fenêtre glissante de cinq minutes.
Le retour sensible exige un audit commité et un affichage frontend de trente
secondes maximum. L'activation attend l'accord du socle, TLS et un test réel.

Le JWE Compact est limité à RSA-OAEP-256 et A256GCM. Le JWK public prévu a
un cache de cinq minutes au plus. Le format JSON chiffré, les vecteurs croisés,
l'identité de B, le routage BIN, la liaison au paiement, la rotation et la
révocation restent à coordonner. Les tests locaux utilisent des données
fictives. Aucun corps sensible ni secret ne doit rejoindre les logs, snapshots
ou caches.

Pour reproduire le test local JWE, exécuter
`mvn -B -pl issuer-core-service "-Dtest=JweDecryptionTests" test`.
Le test génère des clés RSA temporaires et une enveloppe Compact avec le
format JSON provisoire. Pour l'essai interéquipes, partager uniquement
le JWK de simulation et un lot de cas fictifs. Faire produire l'enveloppe
par le client A, la relayer intacte via B et vérifier le résultat côté C.

## Démarrage et validation

Suivre les instructions PostgreSQL et Compose du [README](../README.md).
Utiliser `local,swagger` pour H2 et `docker,swagger` lorsque PostgreSQL est visé.
Ne pas combiner `local` et `docker`. La validation de cette livraison utilise
une base PostgreSQL 16 isolée avec les rôles de test.

```powershell
mvn -B -pl issuer-core-service "-Dcfl33.postgres.tests=true" "-Dapi.version=1.44" clean test
git diff --check
```

## Plan des commits

Les migrations V16 à V28, le dépôt et les fondations cartes/PAN sont déjà dans
`HEAD` (`84ac325`). Les migrations locales V29 à V44 restent à sélectionner.
Les références CFL-35, CFL-62 et CFL-31 sont attestées par l'historique Git
et la documentation locale. Les fiches Jira ne sont pas accessibles ici.

1. `feat(CFL-62): complete card lifecycle and gated disclosure` (V29 à V44).
2. `feat(CFL-62): prepare issuer JWE verification and key publication`.
3. `feat(CFL-35): expose read-only administrative audit`.
4. `docs(CFL-31): prepare Personne 1 handover`.

Les fichiers partagés nécessitent une sélection explicite des portions et des
fixtures qui correspondent à chaque lot. Vérifier `git diff --cached --check`
et compiler et tester la projection isolée de l'index avant chaque commit.
Le premier commit réunit les parcours carte et leurs fixtures communes.
Les contrôles Maven portent sur des instantanés de l’index, indépendamment
des modifications locales des lots suivants.
`.env`, les clés privées et les dumps restent hors index.

## Inventaire Git de préparation

Inventaire du working tree avant sélection. M désigne un fichier suivi modifié. ?? désigne un fichier non suivi.

### Documentation, audit, configuration et composants partag?s

- `M` `README.md`
- `M` `contracts/equipe-c-internal-openapi.yaml`
- `M` `docs/business-rules.md`
- `M` `docs/monetique-integration-guide.md`
- `M` `issuer-core-service/pom.xml`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/entity/AuditEvent.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/enums/AuditAction.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/enums/AuditResourceType.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/repository/AuditEventRepository.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/service/AuditEventReader.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/service/AuditEventWriter.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/common/UniqueConstraint.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/config/IssuerOpenApiConfiguration.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/exception/IssuerExceptionHandler.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/integration/UserServiceClient.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/security/DelegatedIdentityAdapter.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/security/IssuerSecurityConfiguration.java`
- `M` `issuer-core-service/src/main/resources/application-swagger.yml`
- `??` `docs/transmission-personne-1.md`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/audit/controller/AuditEventController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/security/CardAccessDenialAudit.java`

### Domaine bancaire

- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/account/service/AccountOpeningAccess.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/funding/entity/FundingSource.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/ledger/entity/LedgerEntry.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/ledger/enums/LedgerEntryType.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/ledger/service/LedgerEntryService.java`

### Cartes

- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/entity/Card.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/entity/PrepaidBalance.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/entity/VirtualCard.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/repository/CardRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/controller/CardClosureController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/controller/CardConsultationController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/controller/CardIssuanceController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/controller/CardOppositionController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/ClassicIssue.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/ClosureReceipt.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/IssuedCard.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/PrepaidBalanceResponse.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/PrepaidIssue.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/dto/VirtualIssue.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/entity/CardOpposition.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/enums/CardOppositionReason.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/recharge/Recharge.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/recharge/RechargeController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/recharge/RechargeRejection.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/recharge/RechargeRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/recharge/RechargeService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/repository/CardClosureRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/repository/CardOppositionRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/repository/PrepaidBalanceRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardClosureCheck.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardClosureException.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardClosureService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardConsultation.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardIssuanceException.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardIssuanceService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardOppositionException.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardOppositionService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardPendingOperationCheck.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardReadException.java`

### S?curit? des cartes

- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/security/ManifestPanKeys.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/security/PanCryptography.java`
- `M` `issuer-core-service/src/main/java/ma/cartati/issuer/card/security/PanCryptographyConfiguration.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/controller/CardRevealController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/entity/CardRevealRequest.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/CardEncryptionKeyController.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/CardEncryptionKeyResponse.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/CardEncryptionKeyService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/DraftJweCardPayloadDecoder.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweCardPayloadDecoder.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweConfiguration.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweDecryptionService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweKeyProvider.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweProperties.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/jwe/JweRejectedException.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/repository/CardRevealRequestRepository.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/security/CardVerificationService.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/security/SoftwareCardVerification.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardRevealException.java`
- `??` `issuer-core-service/src/main/java/ma/cartati/issuer/card/service/CardRevealService.java`

### Tests

- `M` `issuer-core-service/src/test/java/ma/cartati/issuer/IssuerOpenApiTests.java`
- `M` `issuer-core-service/src/test/java/ma/cartati/issuer/card/security/PanBackfillPostgresTests.java`
- `M` `issuer-core-service/src/test/java/ma/cartati/issuer/card/security/PanRotationPostgresTests.java`
- `M` `issuer-core-service/src/test/java/ma/cartati/issuer/identity/service/IdentityVerificationPostgresTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/CardRevealOpenApiTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/card/jwe/JweDecryptionTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/card/security/SoftwareCardVerificationTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/integration/UserServiceReauthenticationTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/security/AuditEventControllerTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/security/CardIssuanceControllerTests.java`
- `??` `issuer-core-service/src/test/java/ma/cartati/issuer/security/CardRevealControllerTests.java`

### Migrations

- `??` `issuer-core-service/src/main/resources/db/migration/V29__allow_card_issuance_audit.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V32__create_prepaid_recharges.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V35__allow_card_consultation_audit.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V36__create_card_oppositions.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V38__create_card_closures.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V40__allow_prepaid_closure_ledger.sql`
- `??` `issuer-core-service/src/main/resources/db/migration/V43__create_card_reveal_requests.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V30__bind_card_cvv_key_versions.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V31__enforce_prepaid_issuance_invariants.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V33__grant_prepaid_recharge_access.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V34__enforce_virtual_issuance_invariants.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V37__restrict_card_opposition_writes.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V39__allow_definitive_card_closure.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V41__allow_definitive_prepaid_closure.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V42__enforce_prepaid_closure_consistency.sql`
- `??` `issuer-core-service/src/main/resources/db/postgresql/V44__restrict_card_reveal_access.sql`
