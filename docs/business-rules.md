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
| C-ACC-01 | Ouverture et numérotation | AGENT | Client existant de rôle CLIENT, identité VERIFIED | Plusieurs comptes possibles, compte actif à zéro, numéro fictif CPT- à douze chiffres issu d'une séquence sans cycle | Client inéligible ou séquence épuisée | Entité et générateur implémentés. Contrôles du service à implémenter. `BankAccountTests`, `IssuerCoreApplicationTests`, tests PostgreSQL. |
| C-ACC-02 | Blocage et clôture définitive | AGENT pour la clôture | Clôture depuis ACTIVE et soldes nuls, agent authentifié, date au moins égale à l'ouverture | ACTIVE ⇄ BLOCKED. À la clôture, conserver le compte et tracer l'agent et la date | Compte BLOCKED ou CLOSED, fonds ou réservations. Avant l'exposition, le service devra contrôler les opérations en cours et les cartes utilisables ou réactivables | Domaine implémenté, contrôles associés à implémenter. `BankAccountTests`. Remboursements tardifs exclus du périmètre académique actuel. |
| C-CARD-01 | Provision et plafonds | CLIENT consulte | Carte classique liée à un compte, prépayée avec provision propre, virtuelle temporaire liée à une source | Plafonds bancaires fixes. Budget maximal de carte virtuelle distinct des plafonds | Aucun rôle ne peut modifier les plafonds | À implémenter. Le PUT de plafonds du brouillon contredit la règle validée. |
| C-LEDGER-01 | Dépôts simulés et traçabilité | AGENT pour le dépôt | Opération autorisée | Tracer les mouvements et conserver les écritures définitives | Aucune modification ou suppression ordinaire d'une écriture définitive | À implémenter. |
| C-AUD-01 | Audit métier des comptes | Acteur authentifié, consultation future ADMIN | Écriture de succès dans la transaction métier. Refus ou échec après rollback | Événement immuable, liste positive de champs, un succès par premier traitement idempotent | Acteur anonyme traité par la sécurité. Erreur d'audit de succès annule l'opération. Erreur d'audit d'échec préserve l'erreur initiale | Module implémenté. Raccordement métier et consultation HTTP à implémenter. Tests `AuditEventWriterTests` et suite PostgreSQL. |

## Écarts et décisions ouvertes

- Le brouillon HTTP illustre encore l'identifiant client par `CLIENT001` alors que le domaine utilise les UUID du User Service.
- Les transitions de vérification d'identité ci-dessus correspondent au comportement implémenté. Toute extension et l'exposition définitive du PUT restent à valider.
- Les règles de rejeu au-delà de la même clé, l'arbitrage capture/reversal, les valeurs de plafonds, les délais interéquipes et l'authentification B–C restent à confirmer. Le périmètre actuel utilise MAD. Aucun plafond de nombre de comptes par client n'est fixé.
