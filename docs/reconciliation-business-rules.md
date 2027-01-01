# CFL-98 — Règles métier du rapprochement B–C

**Parent CFL-97 · Équipe C · Document de travail à valider**

Pour une journée métier, déterminer si chaque mouvement déclaré par le Switch
(B, attendu) correspond à une écriture définitive de la banque émettrice
(C, constaté), et réciproquement. Un solde net identique peut cacher deux
erreurs opposées. Le contrôle porte donc sur chaque opération.

Les règles **établies** ci-dessous proviennent du [contrat interne](../contracts/equipe-c-internal-openapi.yaml)
(`ReconciliationLedgerEntry`, `Discrepancy`, `Resolution`, `Report`), des
[règles bancaires](business-rules.md) et des [fondations CFL-89 à CFL-95](reconciliation-foundations.md).
Les **propositions** ne valent pas accord entre équipes. Le contrat externe
B–C n’est pas présent dans cette copie du dépôt. Le format B décrit ici
est celui de [CompensationImportRequest](../reconciliation-service/src/main/java/ma/cartati/reconciliation/compensation/dto/CompensationImportRequest.java).
Le brouillon externe `contracts/equipe-c-external-openapi-0.2.1-draft.yaml`
consulté au commit `148e3ac` précise que la référence de compensation d’un
remboursement reprend exactement `refundId`. Il ne garantit pas l’unicité
globale entre sources et types. La confirmation avec B reste ouverte.

## 1. Périmètre établi

| Source | Entrée et limites |
|---|---|
| B | Fichier `VALIDATED` identifié par `fileId` et `businessDate`. Lire toutes les tranches avec `findByFile_FileIdOrderByPositionAsc`. Garder la position de chaque ligne, doublons compris. La validation d’intégrité ne prouve pas la concordance financière. |
| C | Le contrat prévoit `GET /api/internal/ledger` avec `businessDate`, réservé au service de réconciliation authentifié. Le [raccordement CFL-100](reconciliation-issuer-integration.md) reste fermé en attente des accords de sécurité et de calendrier. Aucun accès direct à la base Issuer Core. |
| Exécution | Un seul moteur `ReconciliationBatchEngine`. L’orchestrateur fournit `batchId`, `compensationFileId`, `fileId` et `businessDate`. Réutiliser les états et l’audit existants. |

Seules les captures et les remboursements comptabilisés entrent dans le calcul.
Exclure dépôts, recharges, autorisations, réservations, libérations et restitutions
à la clôture. Une annulation sans débit ne produit aucune capture à rapprocher.

La date métier est une date ISO 8601. Les instants, dont `createdAt`, sont en
UTC. Utiliser les bornes de `BusinessDayProperties` sans imposer une clôture
interéquipes. La clôture locale par défaut à 00:00 UTC et le délai de grâce
ne fixent pas la politique des retards. B ne fournit pas d’horodatage par ligne.

**Proposition de sécurité financière.** Vérifier que les deux sources couvrent
la même période et sont complètes avant de conclure à une absence. Si C est
indisponible, incomplet ou renvoie une réponse invalide, faire échouer le batch
sans publier de résultats partiels. Un résultat vide confirmé est exploitable.
Ne jamais assimiler une erreur réseau à zéro écriture.

## 2. Identité et comparaison

| Champ | Règle |
|---|---|
| `transactionId` | Identifiant initial de A, transmis inchangé. Une même transaction peut regrouper une capture et plusieurs remboursements. |
| `CAPTURE` | Comparer l’`operationId` de capture B à la référence de l’écriture C de débit (`DEBIT`). |
| `REFUND` | C inscrit le `refundId` dans `operationId`. B doit confirmer cette même convention dans sa ligne de crédit (`CREDIT` côté C). Chaque remboursement partiel ou total possède sa propre référence. |
| Montant | Comparaison exacte en centimes entiers, sans tolérance, arrondi ni conversion de change. Le type donne le sens du flux. Convertir exactement le `BigDecimal` métier à la frontière du contrat. |
| Devise et type | Comparer les codes tels que reçus. Ne pas supposer MAD unique. Conserver les identifiants exacts, sans changement de casse, suppression de zéros ni tronquage. |
| État C | `transactionStatus` décrit l’état courant. Une capture reste définitive lorsque la transaction devient `REMBOURSEE`. Un remboursement partiel peut laisser la transaction `CAPTUREE`. |

Le journal C impose l’unicité locale de `(funding_source_id, entry_type, operation_id)`.
B ne transmet pas la source. L’unicité globale de `operationId` ne peut donc pas
être déduite du schéma. Ne jamais apparier par montant seul, par ordre des lignes
ou par `transactionId` seul.

### Algorithme proposé, sous réserve de validation des identifiants

1. Conserver les occurrences distinctes et regrouper les candidats par
   `operationId` exact sur la journée, toutes devises et tous types confondus.
2. Pour une occurrence de chaque côté, comparer transaction, type, devise
   et montant. Contrôler la cohérence du sens de l’écriture C. Une paire
   conforme compte une fois. Une divergence produit un écart par motif
   applicable. Ne pas compter aussi deux absences pour la même paire.
3. Pour une référence présente d’un seul côté, qualifier l’absence après
   contrôle de complétude. Deux références différentes restent distinctes,
   même si les montants et la transaction coïncident.
4. En présence de répétitions, conserver toutes les occurrences. Pour un
   doublon avéré, proposer un écart par groupe et par côté, sans sélectionner
   arbitrairement une ligne conforme. Conserver aussi l’absence éventuelle
   du groupe opposé. Si plusieurs sources ou types peuvent légitimement
   partager la référence, suspendre la conclusion sur ce groupe jusqu’à
   clarification de la clé. Ne pas publier un résultat définitif ambigu.

### Comportement du moteur local

`ReconciliationMatcher.compare` attend le fichier validé du batch et la liste
complète des écritures C pour la même date métier. L’appelant doit vérifier
la complétude et le périmètre avant l’appel. Un journal indisponible ne doit
jamais être remplacé par une liste vide. La comparaison utilise les références
exactes et conserve l’ordre B puis les opérations présentes uniquement chez C.
Elle tient les deux sources en mémoire pour détecter les répétitions sur toute
la journée. Une paire peut produire plusieurs motifs et un seul résultat.

Pour CFL-102, les lignes B de même référence, transaction, type, devise
et montant produisent un seul `DUPLICATE` par groupe. La première position
porte les motifs du groupe et l’éventuelle écriture C. Toutes les positions
sont conservées et aucune n’est comptée comme rapprochée. L’absence de C
ou une différence avec C reste signalée une seule fois. Cette convention
locale reste à confirmer avec B. Toute répétition côté C ou toute référence
B répétée avec des contenus différents déclenche `AmbiguousOperations`
avant publication. Aucun
`STATUS_MISMATCH` n’est déduit de l’absence de statut chez B.

`ReconciliationClassification.classify` requiert un batch `RUNNING` et une
transaction existante. Elle persiste les résultats et leurs motifs dans
cette transaction. Le raccordement au moteur de batch, la récupération
effective du journal et la génération des rapports restent séparés.

### Catégories du contrat et conditions de détection proposées

| Code contractuel | Situation |
|---|---|
| `MISSING_IN_ISSUER` | Opération présente chez B, absente du journal C complet. |
| `MISSING_IN_CLEARING` | Écriture C sans ligne B dans le périmètre complet de compensation. |
| `DUPLICATE` | Répétition d’une identité métier réputée unique, y compris si les contenus diffèrent. |
| `TRANSACTION_MISMATCH` | Même référence d’opération non ambiguë, transactions différentes. |
| `OPERATION_TYPE_MISMATCH` | Même référence non ambiguë, capture d’un côté et remboursement de l’autre. |
| `CURRENCY_MISMATCH` | Devises différentes. Aucun calcul de différence monétaire entre ces devises. |
| `AMOUNT_MISMATCH` | Montants différents dans une même devise pour une paire comparable. |
| `STATUS_MISMATCH` | Réservé à une incompatibilité d’état démontrable. B ne fournit pas de statut. Ne pas inventer de statut B ni assimiler une capture remboursée à un écart. Déclencheur à valider. |

Une direction incompatible avec le type ou un état hors contrat signale une
incohérence de la source C. Proposition : bloquer le calcul et demander une
vérification, sans créer une nouvelle catégorie d’API.

## 3. Cycle de vie et traçabilité

Le contrat énumère quatre états. CFL-102 applique les transitions suivantes.

| Départ | Arrivée | Condition |
|---|---|---|
| Détection initiale | `DETECTED` | Résultat du moteur persisté avec son batch. |
| `DETECTED` | `RESOLVED` | Un ADMIN actif a vérifié l’écart et fourni une justification. |

`RESOLVED` est terminal. `UNDER_REVIEW` et `CORRECTED` restent réservés.
La réouverture est interdite. Le contrat ne prévoit qu’une
route de résolution avec commentaire obligatoire et clé d’idempotence.
Les modalités de prise en charge et de correction restent à valider avant
toute extension. Une résolution ne modifie ni solde, ni journal, ni fichier B.

Pour reconstituer une décision, relier batch, journée, fichier, positions B,
références C disponibles, motif, valeurs comparées et horodatage UTC. Pour
une action administrative, tracer acteur authentifié, ancien et nouvel état,
commentaire motivé et horodatage. Exclure les secrets et données sensibles
des traces et commentaires. Préserver le constat initial après résolution.

## 4. Totaux et contrôles

Calculer séparément par batch, journée et devise, sur toutes les occurrences
de chaque source, y compris les doublons. Ne jamais multiplier les montants
par le nombre d’anomalies ni compenser des devises différentes.

| Champ | Calcul en centimes |
|---|---|
| `capturedExpected`, `refundedExpected` | Sommes brutes positives ou nulles de B par type. |
| `capturedActual`, `refundedActual` | Sommes brutes positives ou nulles de C par type. |
| `totalExpected` | `capturedExpected - refundedExpected` |
| `totalActual` | `capturedActual - refundedActual` |
| `totalDifference` | `totalActual - totalExpected`, éventuellement négatif. |
| `difference` d’un écart | `actualAmount - expectedAmount` si les deux montants sont connus et comparables. Laisser absent si un côté manque. |
| `matchedCount` | Convention locale CFL-103 : nombre de paires conformes, une fois par opération. |
| `discrepancyCount` | Convention locale CFL-103 : nombre de constats distincts, y compris ceux résolus ultérieurement. |

Une absence contribue zéro à la somme du côté vide sans fabriquer un montant
observé sur la ligne. Pour un remboursement, le signe de la différence de
ligne est inversé dans la variation du net. Conserver les agrégats exacts en
`BigInteger` comme le validateur existant. Vérifier les bornes int64 avant
restitution. En cas de dépassement, ne jamais tronquer ni saturer.

### CFL-103 — Génération et consultation

La classification produit un rapport par batch et par devise, enregistré
avec les constats dans la transaction de l’appelant. La date métier est
celle du fichier du batch. Les écritures de chaque source sont additionnées
une seule fois par occurrence, indépendamment du nombre de motifs.
Exemple fictif : B déclare deux fois 1 123 centimes et C une fois 1 000.
Le rapport indique 2 246 attendus, 1 000 constatés et une différence de
−1 246. Les motifs DUPLICATE et AMOUNT_MISMATCH donnent deux constats.

Le contrat interne exige des compteurs, sans spécifier le cumul des motifs.
Le brouillon externe au commit `148e3ac` ne tranche pas ce point.
Localement, chaque motif compte une fois dans la devise B ou, en l’absence
de ligne B, dans la devise C. Une différence de devise ne compte donc pas
deux fois. Confirmer cette convention avec B. La résolution administrative
ne réécrit pas le rapport historique.

`GET /api/reconciliation/batches/{id}/report` exige un ADMIN actif. Le
contrat prévoit un objet unique. Le service renvoie 200 pour un rapport
représentable, 404 sans rapport (y compris deux sources vides), 409 en
présence de plusieurs devises ou si un montant dépasse int64. Il ne
choisit aucune devise par défaut. Cette lecture ne déclenche aucun calcul.
Le lancement via l’orchestrateur reste à raccorder dans CFL-104.

## 5. Idempotence et reprise

- **Import existant.** Une reprise identique rend le reçu historique
  `201 RECEIVED`, même après validation. Un même `fileId` associé à un
  contenu différent entraîne un conflit. Le rejeu du fichier ne crée pas
  de doublon de ligne. Les répétitions présentes dans le fichier sont conservées.
- **Admission existante.** Un ADMIN actif lance un fichier `VALIDATED`.
  Même acteur, clé et fichier retrouvent le batch et son état courant.
  Changer de fichier sous la même clé ou demander un second batch actif
  pour le fichier donne HTTP 409. Une relance explicite après terminaison
  conserve l’historique et crée une nouvelle exécution avec une nouvelle clé.
- **Moteur proposé.** Exécuter hors transaction d’orchestration. Publier
  atomiquement constats, correspondances et totaux une seule fois par
  `batchId`. Retourner après commit. En cas d’échec, annuler les écritures
  du moteur et propager l’exception. L’orchestrateur gère `PENDING`,
  `RUNNING`, `COMPLETED` et `FAILED`. Un batch terminé avec écarts reste
  `COMPLETED`. Après arrêt entre commit et clôture, vérifier les résultats
  persistés avant toute reprise. Aucune relance automatique décidée ici.
- **Résolution CFL-102.** Même acteur, même écart, même clé et même
  commentaire rendent la décision initiale sans nouvelle transition ni
  nouvel audit de succès. Un changement de contenu sous la même clé entraîne
  HTTP 409. Voir les [règles de persistance](reconciliation-persistence.md).

## 6. Cas de recette fictifs

Chaque ligne du tableau représente un batch indépendant en MAD. Les montants
sont en centimes. Les références identiques désignent la même transaction,
sauf indication contraire.

| B | C | Résultat attendu selon les propositions |
|---|---|---|
| Capture CAP1 de 10 000, remboursements R1 de 3 000 et R2 de 7 000 | Mêmes écritures, transaction remboursée | 3 paires, 0 écart, nets 0 et 0. |
| Capture CAP2 de 5 000 | Vide confirmé | `MISSING_IN_ISSUER`, différence nette −5 000. |
| Vide confirmé | Remboursement R3 de 800 | `MISSING_IN_CLEARING`, différence nette −800. |
| R4 de 500 | R4 de 700 | `AMOUNT_MISMATCH`, différence de ligne +200, différence nette −200. |
| Deux captures CAP3 de 900 identiques | Une CAP3 de 900 | Doublon B, brut B 1 800, brut C 900, différence −900. |
| Captures CAP4 de 800 et CAP5 de 200 | CAP4 de 700 et CAP5 de 300 | Deux écarts de montant malgré un net identique. |
| CAP6 en MAD | CAP6 en EUR | Écart de devise, aucune soustraction interdevises. |
| Fichier validé | Délai de lecture dépassé | Échec technique, aucun faux écart d’absence. |

## 7. Décisions à obtenir avant implémentation

| Responsable | Validation attendue |
|---|---|
| B et C | Portée d’unicité des références, correspondance `refundId` vers `operationId`, réutilisation entre types ou journées, traitement des fichiers rectificatifs et de plusieurs fichiers par jour. |
| B et C | Fuseau, bornes inclusives et exclusives, clôture, grâce, retards, remboursements d’une journée antérieure, montants nuls et traitement des doublons. |
| Issuer Core et réconciliation | Disponibilité et complétude de la lecture du journal, authentification, instant de référence reproductible, délais, direction invalide et cas justifiant `STATUS_MISMATCH`. |
| Équipe C | Valider la multiplicité des écarts, les compteurs, le cycle administratif, les preuves, les droits, la reprise après interruption et le traitement des résolutions lors d’un nouveau batch. |
| Responsables du contrat | Le validateur accepte plusieurs devises et le fichier vide. `Report` impose une devise unique et des montants int64. Définir la restitution multidevise, le cas sans devise et les dépassements avant toute modification du contrat. |

La validation de ces points est indépendante de la rédaction du présent
document. Aucun changement d’API, de schéma de données ou de droits n’est
introduit par CFL-98.
