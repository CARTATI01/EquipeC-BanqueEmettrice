# Guide d'intégration monétique

## Métadonnées internes

`CardRepository.findByCardReference` résout une référence opaque après
authentification et autorisation. Cette référence ne prouve aucune
habilitation. `Card.getFundingSourceId`, `getStatus`, `getExpirationDate` et
`getPolicy` fournissent les données du contrôle métier sans PAN complet.
`VirtualCard` expose son instant d'expiration, le budget exact et le
contrôle `permitsMerchant`. Les comparaisons d'expiration et le passage
à USED doivent suivre la convention interéquipes à confirmer.

## Source de financement et concurrence

Dans une transaction d'écriture READ COMMITTED, appeler
`FundingSourceRepository.findByIdForUpdate` avant de charger la source.
Revalider la carte et la source après acquisition du verrou. Les nouvelles
autorisations exigent une source active. La capture ou la libération
d'une réservation existante suit les règles de FundingSource. Les
modifications d'éligibilité et la clôture du compte doivent réutiliser
ce verrou pour empêcher une émission ou une autorisation concurrente.
L'ordre source puis carte ou transaction reste à préciser et tester
avant le raccordement. Réutiliser LedgerEntry, audit et idempotence dans
la transaction propriétaire. Les primitives ne simulent ni l'admission
des paiements ni la résolution du contrôle de clôture.

Pour CAPTURE et REFUND, suivre le contrat de
`LedgerEntryService.record` et conserver le transactionId inchangé.
Pour la recharge, confirmer l'origine autorisée des fonds, le rôle et
le niveau d'identification. Le plafond de provision, le crédit, le
journal, l'audit et le rejeu doivent être traités atomiquement. Une
restitution préalable à la clôture exige son propre flux validé.

## Protection des données

`PanProtection` est une primitive isolée. Elle authentifie l'UUID de
carte et la version de clé dans AES-256-GCM. Son `NonceSource` devra
allouer des nonces uniques par clé entre tous les processus et après
redémarrage. Une implémentation mémoire est réservée aux tests.
L'empreinte HMAC-SHA-256 utilise une clé distincte. La rotation
doit préserver le contrôle des doublons pendant le recouvrement des
versions. Le stockage, le fournisseur de clés et la résolution du PAN
ne sont pas raccordés. Garder séparées les clés AES, HMAC, JWE et JWT.
Effacer les octets déchiffrés dès la fin du traitement autorisé.
Aucune valeur sensible dans les erreurs, logs, audits ou snapshots.

Le contrat externe prévoit JWE Compact avec RSA-OAEP-256 et A256GCM.
Seul C déchiffre. La plage BIN de test, la canonisation du PAN, le
CVV non conservé et sa validation, le canal de remise, la rotation et
l'authentification des services restent à coordonner. Les contrôles
s'inspirent de PCI DSS 4.0.1, du secret professionnel de la loi 103-12
et de la confidentialité de la loi 09-08. Ils n'établissent ni une
qualification PCI ni un dispositif réglementaire AML complet.

## Plafonds et tests

La révision 1 est chargée par V21. À l'émission, utiliser
`CardLimitPolicyRepository.findByTypeAndIdentificationLevelAndRevision(type, level, 1)`.
Le niveau est obligatoire pour PREPAID et vaut `null` pour CLASSIC et
VIRTUAL. Une politique absente ne doit pas produire de plafond de repli.
La carte conserve sa référence de version. Pour une carte existante,
`Card.getPolicy()` donne la politique attribuée. `getDailyLimit()` et
`getMonthlyLimit()` retournent des BigDecimal en MAD. `getProvisionMax()`
et `getVirtualBudgetMax()` sont des restrictions distinctes et facultatives
selon le produit. La conversion des réponses vers les centimes doit être
exacte. Le binôme fournit LimitUsage et les compteurs
réels par fenêtre pour l'autorisation. Ne pas exposer de compteurs
fictifs. Le PUT du brouillon de plafonds demande une correction
contractuelle approuvée.

Les tests à compléter lors des raccordements incluent l'émission contre
clôture, la recharge contre paiement, l'usage unique concurrent,
l'opposition contre autorisation, le rollback des écritures et
l'absence de secrets lors d'une erreur JWE ou SQL. Utiliser PostgreSQL
isolé pour les courses, avec des références et des clés fictives.
