# AGENTS.md — CARTATI, Équipe C

## 1. Contexte du projet

CARTATI est un projet pédagogique de simulation monétique interbancaire.

- Équipe A : banque acquéreuse.
- Équipe B : Switch interbancaire.
- Équipe C : banque émettrice.
- Toutes les données bancaires et personnelles utilisées pour les tests doivent être fictives.

Notre dépôt correspond exclusivement à l'équipe C.

## 2. Architecture

Respecter les deux microservices existants :

- issuer-core-service : gestion bancaire, cartes, autorisations, réservations, captures, annulations, remboursements et écritures financières.
- reconciliation-service : compensation, rapprochement, détection des écarts et rapports.

Réutiliser le socle commun : User Service, API Gateway, Eureka Discovery, JWT et Redis.

Ne pas dupliquer les fonctionnalités du socle.

Respecter l'organisation Package by Feature existante. Ne pas restructurer inutilement le projet.

L'Équipe C représente une seule banque émettrice fictive. Ses comptes, cartes
et sources de financement lui appartiennent implicitement. Ne pas créer
d'entité `Bank`, ajouter de `bankId` ni introduire de mécanisme multibanque.
L'identification bancaire et les plages BIN seront configurées au besoin.
Leurs valeurs restent à coordonner avec l'Équipe B.

## Règles communes obligatoires CARTATI

1. Échanger des montants entiers en centimes. Utiliser `BigDecimal` en Java, jamais `double` ou `float`.
2. L'Équipe A génère le `transactionId`. Le transmettre inchangé jusqu'à C et le renseigner dans les logs transactionnels.
3. Une même demande rejouée retourne la même réponse, sans double débit ni nouvel effet de réussite.
4. Partager les statuts `EN_ATTENTE`, `AUTORISEE`, `REFUSEE`, `ANNULEE`, `CAPTUREE` et `REMBOURSEE`. Documenter et respecter les transitions autorisées.
5. Utiliser les codes de refus validés pour solde insuffisant, carte bloquée, carte expirée, plafond dépassé, OTP invalide, suspicion de fraude et banque indisponible. Respecter les valeurs exactes des contrats partagés.
6. Documenter les timeouts et la procédure d'annulation sans deuxième débit.
7. Protéger les soldes et provisions contre les accès simultanés.
8. Masquer le PAN partout sauf pendant son traitement autorisé chez l'émetteur. Exclure des logs le PAN complet, le CVV et l'OTP.
9. Utiliser ISO 8601 en UTC pour les dates échangées et restituées.

Les tests d'intégration monétique devront couvrir un paiement accepté, chaque
code de refus, un timeout de l'émetteur suivi d'une annulation automatique,
une demande répétée, les remboursements total et partiel, et la réconciliation
avec une transaction manquante. Voir [les règles métier](docs/business-rules.md).

## 3. Environnement technique

- Java 21.
- Spring Boot et Spring Cloud : conserver les versions actuelles du projet.
- Maven.
- Spring Data JPA.
- PostgreSQL.
- Flyway.
- Docker Compose.
- JUnit.

Respecter les bases de données séparées cartati, issuer_core et reconciliation.

Chaque microservice accède uniquement à sa propre base avec les rôles PostgreSQL prévus.

Flyway gère les migrations. Hibernate utilise ddl-auto: validate.

Ne jamais supprimer les volumes ou les données existantes sans autorisation explicite.

## 4. Règles métier validées

- Aucun découvert bancaire autorisé.
- Aucun solde disponible négatif.
- Les comptes bancaires sont créés avec un solde initial nul.
- Les dépôts sont simulés et réalisés par un agent autorisé.
- La vérification d'identité est simulée et réalisée par un agent.
- Les plafonds bancaires sont prédéfinis et ne peuvent être modifiés ni par le client, ni par l'agent, ni par l'administrateur.
- Le budget maximal choisi à la création d'une carte virtuelle est distinct des plafonds bancaires.
- Une carte classique est associée à un compte bancaire.
- Une carte prépayée possède sa propre provision.
- Une carte virtuelle est temporaire et liée à une source de financement.
- Les mouvements financiers doivent être traçables.
- Les écritures financières définitives ne doivent pas être modifiées ou supprimées par les opérations métier ordinaires.

## 5. Gestion monétaire

Utiliser BigDecimal pour les montants Java, jamais float ou double.

Respecter les montants entiers en centimes dans les contrats API.

Effectuer des conversions exactes.

Distinguer :

- bookedBalance : solde comptable.
- reservedAmount : montant réservé.
- availableBalance : solde disponible calculé.

availableBalance = bookedBalance - reservedAmount.

Garantir la cohérence des soldes et des réservations.

Centraliser les opérations financières dans FundingSource.

## 6. Sécurité et identité

Réutiliser le mécanisme JWT du socle commun.

Ne pas créer un nouveau système d'authentification.

Ne pas dupliquer l'entité User ou la table users.

Utiliser les UUID des utilisateurs du User Service comme références externes.

Ne pas créer de relations JPA entre les bases de différents microservices.

Vérifier les rôles CLIENT, AGENT et ADMIN ainsi que la propriété des ressources.

Ne jamais faire confiance à un identifiant utilisateur transmis par le client pour déterminer l'identité authentifiée.

Ne jamais exposer ou journaliser des secrets, mots de passe, OTP, CVV ou PAN complets.

Ne jamais lire ou afficher le contenu du fichier .env sans autorisation explicite.

HTTP entre Issuer Core et User Service est réservé au développement isolé.
Hors développement, utiliser TLS avec validation du certificat et coordonner
son intégration avec le responsable du socle commun.

Pour les futures fonctionnalités de carte, le client chiffre le PAN, le CVV
et la date d'expiration avant de les transmettre à l'Équipe A. Utiliser JWE
Compact Serialization avec `RSA-OAEP-256` pour le chiffrement de clé et
`A256GCM` pour le chiffrement du contenu. Seule la banque émettrice détient la
clé privée de déchiffrement. Les clés JWT et les clés de chiffrement des cartes
doivent être indépendantes.

Ne jamais persister les enveloppes JWE reçues, le CVV ou l'OTP brut. Exclure les
données sensibles des logs, traces, exceptions et réponses d'erreur, y compris
des diagnostics HTTP et SQL. La persistance éventuelle du PAN chiffré chez
l'Équipe C reste à valider avant l'implémentation des cartes. La distribution,
la rotation et la révocation des clés restent à valider entre les équipes.

## 7. Idempotence et concurrence

Toute opération financière doit être protégée contre les doubles traitements.

Prévoir des identifiants d'opération stables, des contraintes d'unicité et une persistance atomique des effets financiers.

Pour chaque future opération idempotente, définir explicitement les champs
autorisés dans la représentation canonique qui produit `requestHash` et dans
`responseSnapshot`. Exclure des deux les données de carte sensibles, les OTP,
les enveloppes JWE et les jetons d'authentification.

Utiliser les transactions Spring et les mécanismes de verrouillage JPA appropriés.

Prévenir :

- Les doubles dépôts.
- Les doubles débits.
- Les doubles remboursements.
- Les pertes de mise à jour concurrentes.
- Les incohérences entre capture et reversal.
- Les réservations concurrentes dépassant le solde disponible.

Tester les accès concurrents sur PostgreSQL lorsque le comportement dépend des verrouillages de la base.

Ne pas considérer les tests H2 comme une preuve suffisante de la gestion de concurrence PostgreSQL.

Les règles exactes d'arbitrage capture/reversal et de rejeu entre operationId et Idempotency-Key restent à confirmer.

## 8. Contrats API First

Respecter contracts/equipe-c-internal-openapi.yaml.

Le contrat externe sera ajouté ultérieurement.

Ne jamais modifier, supprimer, renommer ou ajouter une API sans autorisation explicite.

Conserver les URL, méthodes HTTP, paramètres, DTO, structures JSON et codes HTTP des contrats existants.

Signaler les incohérences entre les contrats et les règles métier avant toute correction.

Le PUT de modification des plafonds reste présent dans le brouillon, mais contredit la règle métier validée. Ne pas implémenter cette capacité sans résolution explicite.

Ne pas inventer les API externes manquantes.

## 9. Sprint 1

Respecter les tâches Jira existantes :

- CFL-31 : Implémentation du domaine bancaire.
- CFL-32 : Analyse et définition des règles métier bancaires.
- CFL-33 : Gestion de la vérification d'identité des clients.
- CFL-34 : Gestion des sources de financement.
- CFL-35 : Gestion des comptes bancaires.
- CFL-36 : Gestion des dépôts bancaires.
- CFL-37 : Gestion des écritures financières.
- CFL-38 : Tests unitaires et d'intégration.

Les principales entités prévues sont IdentityVerification, FundingSource, BankAccount, Deposit, LedgerEntry et IdempotencyRecord.

Respecter le diagramme de classes validé et demander confirmation avant toute modification structurelle.

## 10. Qualité du code

Séparer les responsabilités entre :

- entity
- enums
- repository
- service
- dto
- mapper
- controller

Ne pas exposer directement les entités JPA dans les API.

Placer les règles métier dans les entités ou services appropriés.

Éviter les setters publics permettant de contourner les invariants financiers.

Ajouter les contraintes SQL nécessaires et les migrations Flyway.

Prévoir les droits PostgreSQL nécessaires pour les nouvelles tables, sans donner de privilèges excessifs aux comptes applicatifs.

Écrire des tests unitaires et d'intégration progressivement.

## 11. Git et méthode de travail

Utiliser les identifiants Jira dans les branches, commits et pull requests métier.

Ne jamais créer automatiquement une branche, un commit, une pull request ou un ticket sans autorisation.

Ne pas écraser les modifications locales existantes.

Ne pas modifier les autres microservices ou le socle sans justification et autorisation.

Pour chaque tâche :

1. Analyser l'existant.
2. Présenter le plan d'implémentation.
3. Signaler les décisions manquantes.
4. Attendre la validation lorsque nécessaire.
5. Implémenter uniquement le périmètre demandé.
6. Exécuter les tests.
7. Fournir un rapport des modifications.
Créer une branche par tâche Jira principale.
Les sous-tâches sont identifiées par leurs clés Jira
dans les messages des commits, sans créer de branches
supplémentaires.

Pour CFL-31, utiliser la branche :
feat/CFL-31-banking-domain.

## 12. Décisions encore ouvertes

Ne pas considérer comme définitivement validés :

- Les transitions autorisées de vérification d'identité.
- Un éventuel plafond du nombre de comptes par client. CFL-35 autorise plusieurs comptes.
- La généralisation de MAD comme devise unique. CFL-34 et CFL-35 utilisent MAD à ce stade.
- Les barèmes exacts des plafonds.
- La durée et le nombre de tentatives OTP de paiement.
- L'arbitrage concurrent capture/reversal.
- Les remboursements tardifs sur compte clôturé.
- L'authentification interservices B-C.
- Les modalités de compensation et les timeouts interéquipes.

Demander une validation avant de trancher ces décisions.
