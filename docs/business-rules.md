# Règles métier CARTATI — Équipe C

Les états décrivent le code disponible. **Implémentée** peut désigner une
garantie du domaine alors que sa route HTTP reste à réaliser. Les références
aux tests désignent les classes de test du dépôt.

## Exigences communes du cahier des charges

| ID | Description | Acteurs | Préconditions | Comportement | Refus ou exception | État et tests |
|---|---|---|---|---|---|---|
| CARTATI-01 | Montants en centimes | A, B, C | Échange ou calcul monétaire | Entier en centimes sur le réseau, `BigDecimal` exact en Java | Fraction de centime, débordement | Implémentée dans FundingSource. Échanges monétiques à implémenter. `FundingSourceTests`. |
| CARTATI-02 | Corrélation transactionnelle | A génère, B et C propagent | Opération monétique identifiée | Propager et journaliser le `transactionId` inchangé dans les événements transactionnels | Format contractuel à confirmer | À implémenter côté monétique. |
| CARTATI-03 | Idempotence | Services traitant la demande autorisée | Même périmètre, clé et données | Rejouer le résultat initial sans doublon financier ou d'audit de succès | Conflit si les données diffèrent pour une même clé | Implémentée pour les succès d'identité et le composant générique. `IdempotencyServiceTests`, `IdentityVerificationPostgresTests`. |
| CARTATI-04 | Statuts communs | A, B, C selon l'opération | Transition contractuelle | Utiliser EN_ATTENTE, AUTORISEE, REFUSEE, ANNULEE, CAPTUREE, REMBOURSEE | Transition hors référentiel | À implémenter. Arbitrage capture/reversal en attente. |
| CARTATI-05 | Refus communs | Service décisionnaire | Refus de paiement | Codes contractuels pour fonds insuffisants, carte bloquée ou expirée, plafond, OTP, fraude et indisponibilité | Valeurs exactes suivant le contrat interéquipes | À implémenter. |
| CARTATI-06 | Timeout et annulation | A, B, C | Délai contractuel dépassé | Annuler selon la procédure convenue sans deuxième débit | Délais et compensation à valider | Décision en attente. |
| CARTATI-07 | Concurrence sur les fonds | Services financiers autorisés | Écritures concurrentes | Transaction, verrou et contrôle de version adaptés | Réservation excessive ou version obsolète | Implémentée pour FundingSource. `IdentityVerificationPostgresTests`. |
| CARTATI-08 | Confidentialité | Tous les acteurs techniques | Données sensibles en circulation | PAN masqué sauf traitement autorisé chez C. Exclure PAN complet, CVV, OTP, JWT, CIN, secrets et JWE brut des diagnostics et journaux métier | Persistance éventuelle du PAN chiffré et gestion des clés à valider | Protection des flux actuels implémentée. Flux carte à implémenter. `DelegatedSecurityTests`. |
| CARTATI-09 | Dates UTC | A, B, C | Horodatage échangé ou restitué | ISO 8601 en UTC, représentation Java `Instant` | Format non conforme | Implémentée dans le domaine. Échanges monétiques à implémenter. `IdentityDtoTests`, `BankAccountTests`. |

Les scénarios interéquipes obligatoires sont listés dans [AGENTS.md](../AGENTS.md).

## Décisions de conception du projet

| ID | Description | Acteurs | Préconditions | Comportement | Refus ou exception | État et tests |
|---|---|---|---|---|---|---|
| C-BANK-01 | Banque émettrice fictive unique | Équipe C | Ressource de l'Équipe C | Appartenance implicite. Identifiant bancaire et BIN configurés si nécessaires | Valeurs du code bancaire et des BIN à coordonner avec B | Implémentée pour le modèle actuel. |
| C-ID-01 | Vérification d'identité simulée | AGENT | Client existant de rôle CLIENT | Sans décision, UNVERIFIED. Transitions implémentées vers VERIFIED ou REJECTED, puis REJECTED vers VERIFIED. Tracer agent et date | CLIENT et ADMIN interdits. VERIFIED vers REJECTED refusée | Domaine et service implémentés. Exposition du PUT sous activation. `IdentityVerificationTests`, `IdentityVerificationServiceTests`, `DelegatedSecurityTests`. |
| C-FUND-01 | Solde et réservations | Futur service financier habilité | MAD au périmètre actuel, montant positif exact | Disponible = comptable − réservé. Crédit et réservation sur ACTIVE. Capture et libération sur ACTIVE ou BLOCKED dans la limite du réservé | Aucun découvert, fonds insuffisants, débordement et opération sur CLOSED refusés | Implémentée. `FundingSourceTests`. |
| C-ACC-01 | Ouverture et numérotation | AGENT | Client existant de rôle CLIENT, statut effectif ACTIVE, identité VERIFIED | Plusieurs comptes possibles, compte actif à zéro, numéro fictif CPT- à douze chiffres issu d'une séquence sans cycle | Client inéligible, clé réutilisée pour une autre cible ou séquence épuisée | Implémentée et exposée dans Issuer Core. Raccordement Gateway à valider. `BankAccountServiceTests`, `BankAccountControllerTests` et suite PostgreSQL. |
| C-ACC-02 | Blocage opérationnel | AGENT | Motif contrôlé, compte ACTIVE pour bloquer et BLOCKED pour débloquer | Blocage de durée indéterminée, déblocage manuel. Soldes, réservations, titulaire et cartes inchangés. Audit atomique | État déjà atteint sous une nouvelle clé ou compte CLOSED | Service et routes PATCH implémentés. `BankAccountStatusOperationsTests`, MockMvc et suite PostgreSQL. |
| C-ACC-03 | Consultation des comptes et soldes | CLIENT propriétaire, AGENT | Acteur authentifié. Pour la liste AGENT, cible CLIENT existante | Comptes ACTIVE, BLOCKED et CLOSED. Liste vide pour un client existant sans compte. Lecture AGENT auditée avant restitution | ADMIN et rôles interdits en 403. Compte absent ou hors périmètre CLIENT en 404. Client cible absent ou de mauvais rôle en 404. Indisponibilité du User Service ou échec d'audit obligatoire en 503 | Implémentée et exposée dans Issuer Core. `BankAccountConsultationTests`, `BankAccountControllerTests` et suite PostgreSQL. |
| C-CARD-01 | Provision et plafonds | CLIENT consulte | Carte classique liée à un compte, prépayée avec provision propre, virtuelle temporaire liée à une source | Plafonds bancaires fixes. Budget maximal de carte virtuelle distinct des plafonds | Aucun rôle ne peut modifier les plafonds | À implémenter. Le PUT de plafonds du brouillon contredit la règle validée. |
| C-LEDGER-01 | Dépôts simulés et traçabilité | AGENT pour le dépôt | Opération autorisée | Tracer les mouvements et conserver les écritures définitives | Aucune modification ou suppression ordinaire d'une écriture définitive | À implémenter. |
| C-AUD-01 | Audit métier des comptes | Acteur authentifié, consultation future ADMIN | Écriture de succès dans la transaction métier. Refus ou échec après rollback | Événement immuable, liste positive de champs, un succès par premier traitement idempotent | Acteur anonyme traité par la sécurité. Erreur d'audit de succès annule l'opération. Erreur d'audit d'échec préserve l'erreur initiale | Module implémenté. Raccordement métier et consultation HTTP à implémenter. Tests `AuditEventWriterTests` et suite PostgreSQL. |

## Écarts et décisions ouvertes

### Cadre juridique de l'ouverture de compte

Ces références décrivent des obligations applicables aux établissements
concernés. CARTATI est une simulation académique et ne démontre pas une
conformité réglementaire complète.

| Référence | Obligation ou principe juridique | Périmètre CARTATI |
|---|---|---|
| JUR-01 · Code de commerce, art. 488 | Vérifier au préalable l'identité et le domicile d'un postulant personne physique à partir des pièces prévues. [WIPO Lex](https://www.wipo.int/wipolex/fr/legislation/details/19790) | KYC simulé par le statut `VERIFIED`. La vérification documentaire et celle du domicile ne sont pas modélisées. |
| JUR-02 · Code de commerce, art. 489 | En cas de pluralité, les comptes d'un même client fonctionnent indépendamment, sauf stipulation contraire. [WIPO Lex](https://www.wipo.int/wipolex/fr/legislation/details/19790) | Plusieurs comptes indépendants sont permis. L'absence de plafond est une décision CARTATI. |
| JUR-03 · Code de commerce, art. 499 | La convention de compte n'entraîne pas à elle seule l'ouverture d'un crédit. [WIPO Lex](https://www.wipo.int/wipolex/fr/legislation/details/19790) | Le solde initial nul et l'interdiction du découvert sont des décisions CARTATI. |
| JUR-04 · Loi 43-05, art. 6, version consultée | Identifier le postulant, vérifier l'existence de comptes déjà ouverts dans l'établissement et se renseigner sur les motifs de la nouvelle demande. [ONUDC, texte français](https://sherloc.unodc.org/cld/en/legislation/mar/act_no._43-05_on_combatting_money_laundering_/loi_43-05.html) | La vérification réglementaire des comptes existants et la justification des ouvertures supplémentaires ne sont pas modélisées. |
| JUR-05 · Loi 103-12, art. 151 | L'ouverture d'un compte visé doit faire l'objet d'une convention écrite, dont une copie est remise au client. [Ministère de la Justice](https://adala.justice.gov.ma/api/uploads/2024/03/15/loi%20relative%20aux%20etablissements%20de%20credit%20et%20organismes%20assimiles-1710514746601.pdf#page=59) · [MaLoi](https://maloi.ma/fr/law/loi-bancaire/article/151) | La convention écrite et la remise de sa copie ne sont pas modélisées. |

### Ouverture et rejeu

Une nouvelle ouverture exige un AGENT authentifié, une cible CLIENT au statut
effectif ACTIVE et une identité VERIFIED. Le User Service fournit le statut
effectif, notamment après expiration d'un blocage temporaire. Le contrôle
distant a lieu avant la transaction d'écriture et n'est pas atomique avec le
commit local. Au sein de la transaction ouverte par l'idempotence, l'ouverture,
son audit SUCCESS et le résultat mémorisé sont validés ou annulés ensemble.

Le même agent et la même clé obtiennent le résultat initial lorsque le
client cible est identique. Une autre cible avec la même clé provoque un
conflit. Le rejeu d'un succès ne réévalue pas l'éligibilité actuelle et ne
modifie pas le compte. Avant un refus d'éligibilité, le service recherche un
succès concurrent déjà validé. Un succès peut encore être validé après cette
seconde lecture. Un nouvel appel avec la même clé pourra alors le retrouver.
Les erreurs ne sont pas enregistrées dans les résultats d'idempotence.

### Consultation, confidentialité et audit

- L'article 180 de la loi 103-12 prévoit le secret professionnel bancaire. [Ministère de la Justice](https://adala.justice.gov.ma/api/uploads/2024/03/15/loi%20relative%20aux%20etablissements%20de%20credit%20et%20organismes%20assimiles-1710514746601.pdf#page=67)
- L'article 3 de la loi 09-08 encadre la finalité et la proportionnalité des données. L'article 23 exige des mesures appropriées de sécurité et de confidentialité. [Texte publié par la CNDP](https://cndp.ma/wp-content/uploads/2023/11/Loi-09-08-Fr.pdf)

La limitation des accès aux besoins de la fonction et la minimisation des
données retournées sont des mesures de confidentialité. L'audit obligatoire
des lectures AGENT et le refus de restituer les données si cet audit échoue
sont des décisions CARTATI.

Le service recherche les comptes d'un CLIENT uniquement dans son périmètre.
Une absence et un compte hors périmètre produisent le même code et le même
message métier. Un client existant sans compte reçoit une liste vide. Le
contrôle distant de la cible d'une liste AGENT vérifie son existence et son
rôle, sans condition ACTIVE ou VERIFIED. Ce contrôle précède la lecture et
n'est pas atomique avec elle. Une panne du User Service bloque cette liste.

L'ouverture et les quatre consultations sont exposées dans Issuer Core.
La frontière HTTP valide les UUID et la devise MAD à l'ouverture. Les refus
authentifiés interceptés par Spring Security sont audités avant la réponse.
Les refus décidés dans le service, dont les recherches hors périmètre, y
sont audités. Les erreurs conservent le format `ApiError`.

Les listes utilisent un instantané PostgreSQL `REPEATABLE READ` et des pages
internes ordonnées par date décroissante puis UUID. Le contrat HTTP attend
un tableau complet, dont la taille et le coût augmentent avec le nombre de
comptes. Les lectures retournent des résultats métier immuables, convertis
exactement en centimes entiers à la frontière HTTP.

L'audit des lectures AGENT valide une transaction d'écriture dédiée avant
restitution. S'il échoue, le service renvoie une erreur technique contrôlée.
Un échec d'audit sur une tentative interdite laisse le refus en vigueur.
Les événements contiennent acteur, rôle, action, UUID cible, date, résultat
et motif contrôlé. La cible d'un refus représente l'UUID demandé, sans
certification de son existence. Les exceptions de sécurité et d'intégration
existantes sont réutilisées.

### Clôture définitive

**C-ACC-04 — Clôture définitive.** Un AGENT authentifié exécute la clôture d'un
compte ACTIVE sans réservation, à solde nul et sans opération financière en
cours. Un compte BLOCKED doit d'abord être débloqué. La clôture est gratuite,
conserve le titulaire, le numéro, le compte et ses historiques, et ne crée
aucun mouvement financier. La restitution d'un solde positif et les
remboursements tardifs restent hors périmètre.

Avant de demander la clôture du compte, l'agent doit faire clôturer manuellement
les cartes classiques et virtuelles liées qui restent utilisables ou
réactivables. Les cartes définitivement expirées, clôturées ou virtuelles à
usage unique déjà consommées ne bloquent pas la clôture. La provision
indépendante d'une carte prépayée ne relève pas du compte. Les contrôles
`PendingOperationClosureCheck` et `LinkedCardClosureCheck` sont obligatoires.
Sans leurs adaptateurs réels, la clôture d'un compte éligible renvoie 503.
Les futurs modules carte et paiement doivent acquérir le verrou racine
`FundingSource`, relire l'état et effectuer leurs écritures dans la transaction
qui détient ce verrou. Un compte CLOSED ne peut plus recevoir de nouvelle
opération financière ni de carte utilisable ou réactivée.

La clôture, ses métadonnées, son audit et son résultat idempotent sont validés
ensemble sous READ COMMITTED. Une même clé et une même demande restituent le
résultat historique. Le changement de motif avec la même clé produit un conflit.
`CUSTOMER_REQUEST` et `BANK_INITIATIVE` identifient l'origine déclarée de la
demande. Le writer d'audit exige un motif métier pour les nouveaux succès.
V13 contrôle les combinaisons de motif renseigné, d'action et de résultat.
La colonne nullable préserve les événements historiques. Le contrat HTTP
déclare encore un champ `reason` texte. La restriction aux deux valeurs
devra être coordonnée avant son exposition.

Le Code de commerce décrit la fin du compte à vue et une période de
liquidation durant laquelle les opérations en cours entrent dans le calcul du
solde définitif. La directive 2/W/2022 de Bank Al-Maghrib traite notamment de
la demande signée, de la notification, de la restitution des moyens de
paiement et de l'information du client. Les conventions types sont
homologuées par l'arrêté 2539-19 et la clôture figure dans les services minimums
gratuits de la directive 1/G/10. [Code de commerce, art. 503 à 505](https://adala.justice.gov.ma/api/uploads/2024/03/01/Code%20de%20commerce_compressed-1709282723074.pdf#page=162) · [Directive 2/W/2022](https://www.mfc.ma/download?filename=D+N%C2%B0+2w2022+relative+aux+conditions+et+modalit%C3%A9s+de+la+cl%C3%B4ture+des+comptes+%C3%A0+vue.pdf) · [Arrêté 2539-19](https://bomaroc.com/acte/arrete/2539-19) · [Directive 1/G/10](https://mahkamaty.com/blog/wp-content/uploads/2013/11/SERVICES_BANCAIRES1.pdf)

L'agent CARTATI est l'exécutant. Le motif d'audit ne prouve pas la demande
signée ou le droit de clôturer. Le solde nul avant clôture est un choix
académique. CARTATI ne modélise ni la liquidation, ni les notifications,
ni la restitution des fonds.

### Blocage opérationnel et déblocage

Seul un AGENT authentifié peut effectuer une transition `ACTIVE → BLOCKED`
ou `BLOCKED → ACTIVE`. Un compte `CLOSED` reste définitif. Le statut du titulaire
est indépendant du compte. Le blocage ne change ni les soldes, ni les
réservations, ni le titulaire ou ses cartes, et ne crée aucune écriture comptable.
Un compte bloqué reste consultable. Les nouveaux crédits ordinaires et les
nouvelles réservations sont refusés par le domaine. Les futures autorisations
doivent aussi refuser ce compte. Une réservation antérieure valide reste
capturable ou libérable selon les règles du domaine.

Les motifs de blocage sont `OPERATIONAL_REVIEW` et `SUSPECTED_ACCOUNT_MISUSE`.
Les motifs de déblocage sont `REVIEW_COMPLETED` et
`ERRONEOUS_BLOCK_CORRECTED`. Le motif est obligatoire pour les deux
transitions. Le motif d'un succès reste dans l'audit, séparé du motif technique
ou de refus. SQL vérifie la cohérence d'un motif renseigné avec l'action et
le résultat. La colonne est nullable pour les succès historiques. Le writer
et le modèle d'événement exigent le motif pour les nouveaux succès de
blocage et de déblocage.

Le service utilise la transaction idempotente `REQUIRES_NEW` sous
`READ COMMITTED`. Il verrouille la ligne `funding_sources` avant de charger
l'entité, puis valide le statut, l'audit SUCCESS et le résultat ensemble.
Le périmètre idempotent couvre l'agent, l'opération, le compte et la clé.
Le motif participe à la comparaison de la demande. Le rejeu restitue le
statut obtenu initialement. Il peut différer de l'état actuel du compte.
Une nouvelle demande qui vise un état déjà atteint est un conflit métier.
Les refus et échecs sont audités après la transaction, sans mémorisation
comme résultat idempotent. Les erreurs techniques remontent sous un message
générique et suivent le futur format central `ApiError`.

Le Code de commerce, articles 392-7 à 392-10, encadre le nantissement de
comptes et certaines restrictions de débit qui en découlent. Le gel des
avoirs au titre de sanctions ciblées relève d'un cadre distinct présenté
par la CNASNU. L'arrêté 2539-19 homologue les conventions types de comptes
bancaires. Le blocage opérationnel interne, sa durée et les permissions
AGENT sont des choix CARTATI. La saisie, le nantissement et le gel réglementaire
restent hors du périmètre académique. [Code de commerce, ministère de la Justice](https://adala.justice.gov.ma/api/uploads/2024/03/01/Code%20de%20commerce_compressed-1709282723074.pdf#page=132) · [Guide CNASNU](https://cnasnu.justice.gov.ma/language/fr/29-06-2022-publication-du-guide-pratique-des-obligations-des-institutions-financieres-et-des-entreprises-et-professions-non-financieres/) · [Arrêté 2539-19, Bulletin officiel n° 6814](https://bomaroc.com/acte/arrete/2539-19)

### Autres décisions ouvertes

- Le brouillon HTTP illustre encore l'identifiant client par `CLIENT001` alors que le domaine utilise les UUID du User Service.
- Les transitions de vérification d'identité ci-dessus correspondent au comportement implémenté. Toute extension et l'exposition définitive du PUT restent à valider.
- Les règles de rejeu au-delà de la même clé, l'arbitrage capture/reversal, les valeurs de plafonds, les délais interéquipes et l'authentification B–C restent à confirmer. Le périmètre actuel utilise MAD. Aucun plafond de nombre de comptes par client n'est fixé.
