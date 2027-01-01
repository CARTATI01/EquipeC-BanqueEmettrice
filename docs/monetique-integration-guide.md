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
versions. Les tables sont disponibles après V22 et V23. Le résolveur
interne et sa recherche ciblée V25 sont disponibles pour les tests.
Le fournisseur de clés vérifiées et le raccordement opérationnel restent à valider.
Garder séparées les clés AES, HMAC, JWE et JWT.
Effacer les octets déchiffrés dès la fin du traitement autorisé.
Aucune valeur sensible dans les erreurs, logs, audits ou snapshots.

Le contrat externe prévoit JWE Compact avec RSA-OAEP-256 et A256GCM.
Seul C déchiffre. Pour CFL-62, `PanGenerator.generateCandidate()` produit
un PAN académique de 16 chiffres (BIN de huit chiffres, sept chiffres
individuels et un chiffre Luhn). Le BIN de simulation `95040001` est commun
aux trois produits et doit être fourni dans `ISSUER_CARD_BIN`.
`PanLuhn.isValid` vérifie le format et le chiffre de contrôle. L'émission
transactionnelle et l'enregistrement de la plage côté Switch restent à
raccorder. La canonisation du PAN dans le flux JWE, le raccordement de la
vérification CVV à l'autorisation, le canal de remise et l'authentification
interservices restent à coordonner. Les contrôles
s'inspirent de PCI DSS 4.0.1, du secret professionnel de la loi 103-12
et de la confidentialité de la loi 09-08. Ils n'établissent ni une
qualification PCI ni un dispositif réglementaire AML complet.

### Adaptateur JWE de l'émetteur

La [fiche de transmission](transmission-personne-1.md) récapitule les
routes, les composants à réutiliser et les conditions de clôture à fournir
par le moteur monétique.

Issuer Core dispose d'un adaptateur interne Nimbus JOSE+JWT. Il accepte
JWE Compact avec les seuls paramètres protégés `alg`, `enc`, `kid`.
`alg=RSA-OAEP-256`, `enc=A256GCM` et `kid=encryptionKeyId` sont
obligatoires. Le moteur appellera `JweDecryptionService.verifyCard` après
avoir authentifié et autorisé le Switch. Cette méthode compare le BIN et
les quatre derniers chiffres au PAN, puis délègue la recherche et la
vérification à `CardVerificationService` et `PanCardResolver`. Elle rend
seulement l'UUID de carte si la vérification réussit. La validité métier du
paiement et la protection anti-rejeu relèvent du moteur.

Le décodeur d'interopérabilité A v1.5.0 attend un JSON UTF-8 avec `pan` et `cvv` comme
chaînes, `expiryMonth` comme entier de 1 à 12, et `expiryYear` comme
entier de 1000 à 9999. Le type numérique de l'année reste à confirmer
avec A. Le décodeur demeure activable via
`issuer.card.jwe.draft-payload-enabled`. Les enveloppes invalides donnent un refus
générique. L'adaptateur efface les buffers qu'il maîtrise après traitement.
Le BIN relayé doit correspondre aux huit chiffres du BIN configuré chez C
et au préfixe du PAN déchiffré.
La journalisation des corps HTTP, requêtes, erreurs et traces sur ce parcours
doit être exclue jusque dans le socle.

Activer les composants internes via `issuer.card.jwe.enabled=true` dans un
environnement isolé. Dans une configuration externe, renseigner
`issuer.card.jwe.active-kid` et, sous `issuer.card.jwe.keys`, une entrée
par kid avec `private-key-file`, `expires-at` et `decrypt-until`.
Le fichier de clé est un PKCS#8 DER RSA d'au moins 2048 bits, à chemin
absolu, réservé au compte du service, monté en lecture seule hors Git et
des images. Ce fournisseur de fichiers vise le développement isolé.
L'environnement partagé requiert un fournisseur et une procédure de
provisionnement approuvés avec le socle.

Pour une rotation, distribuer d'abord le nouveau jeu sur toutes les
instances, puis basculer le kid publié. Conserver l'ancien kid et sa clé
pour le déchiffrement jusqu'à `decrypt-until`, puis les retirer. Utiliser
le même UUID canonique en minuscules pour le `keyId` publié, le `kid`
du JWK et de l'en-tête JWE, et `encryptionKeyId`. Les
changements de configuration nécessitent un redémarrage. Les kids sont
attribués une seule fois. Le contrôle des réattributions entre déploiements,
le délai de recouvrement et la révocation d'urgence restent des procédures
à valider. Le cache consommateur proposé est de cinq minutes au plus, borné
par `expiresAt`.

Proposition de rotation à valider. Pour une activation à l'instant UTC
`T`, renseigner `expires-at` avec `T + 30 jours` et `decrypt-until` avec
`expires-at + 24 heures`. Publier la prochaine clé à la bascule. Les deux
échéances restent explicites et aucun délai de rotation automatique n'est
appliqué par le service.

Le contrôleur de `GET /api/card-encryption-keys/current` est désactivé par
défaut. Sa publication exige que `issuer.card.jwe.enabled` et
`issuer.card.jwe.publication-enabled` soient tous deux à `true`.
Spring Security exige un JWT de service avec le rôle du Switch.
Le contrôleur renvoie uniquement le JWK RSA public et son `kid`. Avant
raccordement, convenir aussi du lien entre l'enveloppe et le contexte
transactionnel, du comportement en cas de rechiffrement lors d'une reprise
et du mapping des refus vers A.

### Consulter les paiements dans Swagger UI

En développement isolé, ajouter le profil `swagger` au profil habituel
(`local,swagger` ou `docker,swagger`). Ouvrir `/swagger-ui/index.html`
sur l’hôte et le port d’Issuer Core puis déplier **Paiements B-C**.
Le document OpenAPI 3 est disponible sous `/v3/api-docs` et
`/v3/api-docs.yaml`. Les appels métier exigent un JWT du Switch.
Les exemples OTP et JWE sont volontairement masqués et non exécutables tels quels.

La [vue Swagger](../issuer-core-service/src/main/resources/openapi/payments.yaml)
est embarquée dans le module pour permettre sa construction Docker autonome.
Après validation interéquipes d’un changement, mettre à jour les opérations et
composants correspondants du contrat et de cette vue. La suite
`PaymentAuthorizationSecurityTests` compare les définitions hors exemples.
`IssuerOpenApiTests` contrôle le document servi et les ressources de Swagger UI.

### CFL-74 — Couverture du contrat externe 0.2.1-draft

Le [brouillon B–C](../contracts/equipe-c-external-openapi-0.2.1-draft.yaml)
décrit huit opérations. En plus de la publication conditionnelle de la clé,
Issuer Core implémente les cinq opérations de paiement suivantes.

| Méthode et chemin | Fonction |
|---|---|
| POST /api/authorizations | Demander une autorisation |
| POST /api/authorizations/{transactionId}/otp | Vérifier le code de paiement |
| POST /api/transactions/{transactionId}/capture | Capturer le paiement |
| POST /api/transactions/{transactionId}/reversal | Annuler le paiement |
| POST /api/transactions/{transactionId}/refunds | Rembourser tout ou partie du paiement |

Deux opérations du brouillon restent sans contrôleur dans le dépôt C.

- **GET /api/transactions/{transactionId}** doit restituer l’état courant.
  La consultation ne remplace pas l’annulation prévue après un timeout.
  B et C doivent convenir de la réponse lorsqu'une annulation précède
  l’autorisation et que le montant est inconnu.
- **POST /api/compensation/files** prévoit des lignes CAPTURE et REFUND.
  Le brouillon prévoit le même reçu pour un même `fileId` et un contenu
  identique, et un conflit si le contenu change. B et C doivent valider le
  format, la date métier, l’heure de clôture et le fuseau de calcul.

Les tests locaux utilisent des exemples du brouillon et des jetons de test.
La validation avec le Switch de l’équipe B reste à réaliser.

### Persistance et rotation du PAN

`POST /api/cards/classic` crée uniquement une carte interne et renvoie
un HTTP 201 masqué. Aucun CVV, PAN complet ou identifiant de clé ne figure
dans la réponse, le snapshot ou l'audit d'émission. Le statut ACTIVE ne
donne pas accès au paiement. Le parcours reste désactivé par défaut et
ne doit pas être activé dans l'environnement partagé.

`CardIssuanceService` combine l'identité déléguée, le verrou de source,
le catalogue V21, `CardPanAttribution.executeIdempotent`,
`CardVerificationService.bindForIssuance` et `AuditEventWriter.recordCardIssuance`.
Pour PREPAID et VIRTUAL, réutiliser
ces briques et la projection masquée en conservant les contrôles
spécifiques de chaque produit. Le schéma V29 enregistre l'audit sans
introduire d'écriture de ledger pour CLASSIC.

`CardPanRepository` insère la protection puis les empreintes dans une
transaction déjà active. Le compte applicatif dispose uniquement d'INSERT
sur ces tables. La lecture sécurisée et les privilèges opérateur pour la
rotation seront définis séparément. Le rôle Flyway conserve la propriété
des tables. Les clés de développement seront injectées par fichiers protégés.

`CardPanAttribution.execute` ouvre une transaction READ COMMITTED pour
chaque tentative. `Attempt.assign` génère le candidat et fournit seulement
ses quatre derniers chiffres à la fabrique de la carte. La carte, la
protection et toutes les empreintes obligatoires sont insérées dans cette
transaction. Seule une violation SQLState `23505` sur
`uk_card_pan_fingerprint`, pendant l'insertion des empreintes, déclenche un
nouveau candidat après rollback. Après dix collisions, l'opération échoue
avec une erreur interne générique.

L'émission passe par `CardPanAttribution.executeIdempotent`, après contrôle
de l'acteur et de ses habilitations. Le composant rejoint la transaction
READ COMMITTED de la tentative dans `IdempotencyService`. Un verrou
consultatif PostgreSQL limité à cette transaction sérialise le périmètre
acteur, opération, ressource et clé, avant la recherche du résultat.
La transaction concurrente relit le résultat commité à son tour. Une
demande divergente échoue avant la génération et un rejeu retourne le
snapshot historique sans appeler le callback.

La fabrication de la carte, les effets financiers et l'audit de succès
utilisent la transaction de la tentative. Le composant exige une
attribution effective avant d'enregistrer un nouveau résultat. Une
collision PAN annule la tentative et relance le contrôle d'idempotence dans
la suivante. Le nonce réservé reste consommé. Éviter les transactions
indépendantes pour les effets métier et reporter les effets externes
après commit. Le contrat de chaque produit devra préciser les champs
autorisés dans la demande canonique et le snapshot. Stocker uniquement
des champs métier approuvés sans PAN, secret ou matériel cryptographique.
Avant l'émission, vérifier aussi la configuration des journaux PostgreSQL.
Les détails d'une violation d'unicité peuvent contenir l'empreinte en hexadécimal.
Coordonner `log_error_verbosity=terse` et la désactivation de la
journalisation des paramètres (`log_parameter_max_length=0` et
`log_parameter_max_length_on_error=0`) avec l'administrateur du socle.
Valider les réglages effectifs et les collecteurs de logs avec une collision
fictive avant l'activation.

L'unicité SQL s'applique dans une version HMAC. Suspendre et drainer les
émissions pour changer les versions obligatoires. Bloquer les instances dont
la configuration ne correspond pas à la version de configuration active,
y compris après restauration. Pendant la coexistence, inscrire les deux
empreintes et compléter l'existant. Avant d'abandonner l'ancienne version,
vérifier la couverture de toutes les cartes, y compris expirées et clôturées.
Pour les éventuelles cartes héritées non protégées, suspendre l'activation
de l'émission jusqu'à résolution avec une source de PAN autorisée.

### Clés et nonces en développement isolé

La migration PostgreSQL V24 crée la politique, ses registres de versions et
le compteur. La politique est vide à l'installation. Le compte applicatif
peut appeler la fonction de lecture verrouillée et consommer une valeur de
la séquence. Il ne peut ni modifier la politique ni réinitialiser le compteur.
H2 reste disponible pour les autres fonctionnalités.

Activer la préparation avec `ISSUER_CARD_CRYPTO_ENABLED=true`, le chemin
absolu `ISSUER_CARD_CRYPTO_KEY_DIRECTORY` et l'UUID approuvé dans
`ISSUER_CARD_CRYPTO_GENERATION`. Le répertoire doit être monté en lecture
seule et réservé au processus. Utiliser des fichiers binaires de 32 octets
`aes-<uuid>.key` et `hmac-<uuid>.key` avec des clés générées indépendamment
par usage et environnement. Sous POSIX, les fichiers doivent être privés.
Sous Windows, l'opérateur doit vérifier les ACL du répertoire et des
fichiers avant activation. Garder les secrets hors du dépôt et des
sauvegardes de la base. Un UUID désigne toujours le même matériel.

Le propriétaire provisionne la politique initiale par `INSERT`. À partir
de V27, l'opérateur habilité change les versions via les fonctions de
transition décrites ci-dessous. Conserver les
registres de générations et de clés AES. La préparation lit la politique
avec `FOR SHARE` dans la transaction d'émission. Une bascule par
`UPDATE` attend sa fin. L'application doit stocker le résultat de
`PanCryptography.prepare` dans cette même transaction. Une ancienne
génération, une politique absente ou un fichier manquant bloque le traitement.

Les nonces sont encodés sur 12 octets avec quatre octets fixes et huit
octets de compteur. Une séquence PostgreSQL unique, sans cycle, évite les
recouvrements même entre clés. L'allocation est validée dans une transaction
distincte avec `synchronous_commit=on` avant le chiffrement. Le serveur
doit avoir `fsync=on`. L'attribution réserve une capacité maximale de la
moitié de `spring.datasource.hikari.maximum-pool-size` par instance
(minimum deux connexions dans le pool, dix par défaut). Elle refuse
immédiatement une attribution excédentaire sans ouvrir de transaction.
Ce plafond évite que les seules attributions occupent toutes les connexions
nécessaires aux réservations de nonce. Dimensionner le pool et la capacité
PostgreSQL pour le trafic des autres fonctionnalités et toutes les instances.
La propriété `issuer.card.crypto.max-concurrent-attributions` permet de
réduire ce plafond. Un appel qui attend une clé d'idempotence occupe déjà
une connexion métier. Dimensionner par instance avec deux connexions par
attribution admise, le pic bancaire et une marge. Par exemple, avec un
pool de dix, un pic de quatre et une marge de deux, limiter les
attributions à deux. Confirmer les valeurs et les délais sous charge
avec le socle avant activation. Aucun pool supplémentaire n'est requis
pour cette intégration.
Un rollback métier ne récupère jamais le nonce. Interdire tout `setval`,
redémarrage de séquence ou partage d'une clé avec une autre base active.
L'épuisement du compteur bloque les écritures.

**Restauration et promotion PostgreSQL.** Avant de connecter un environnement
restauré ou un réplica dont la borne durable est incertaine, arrêter les
émetteurs et bloquer leur accès à la base cible. Révoquer les anciens
identifiants de connexion d'émission sur la cible et arrêter tout processus
susceptible d'accéder à l'ancienne clé en écriture. Provisionner une clé AES
fraîche avec un UUID neuf et une génération neuve, actualiser la configuration
des seuls émetteurs autorisés, puis rétablir les accès. Les anciennes clés
restent réservées au déchiffrement autorisé. Un instantané de la base ne peut
pas détecter seul le recul de sa séquence. En l'absence de preuve sur la
borne ou de nouvelle clé, maintenir les écritures bloquées.

### Résolution interne du PAN

`PanCardResolver.resolve(byte[])` consomme le buffer fourni et l'efface
en sortie, succès ou erreur. Appeler le résolveur avant la transaction
d'autorisation. Il valide Luhn, verrouille la politique pendant la recherche
et interroge les deux versions éventuelles dans une seule requête SQL.
La fonction V25 retourne uniquement l'UUID associé à une version active
et une empreinte. Aucun droit de lecture des tables cryptographiques
n'est accordé au rôle applicatif.

Le résultat contient l'UUID, le type, le statut, la date d'expiration,
la source de financement, l'UUID de politique et, pour les cartes virtuelles,
l'échéance, le budget, l'usage unique et la restriction marchand.
Recharger les états mutables sous les verrous de la transaction
d'autorisation. Le résultat est un instantané de consultation.

Un résultat vide signifie qu'aucun des alias recherchés n'a été trouvé.
Pendant le rattrapage, le primaire doit rester la version de couverture
commune. Un résultat primaire sans alias secondaire est admis. Un alias
secondaire seul signale une absence d'alias obligatoire. Deux UUID différents
signalent une incohérence. Après retrait de l'ancienne version, une carte sans
empreinte active est indiscernable d'un PAN inconnu par cette recherche.
Vérifier donc la couverture intégrale avant toute bascule. La politique absente,
une génération obsolète, une clé non vérifiable ou une défaillance de la
recherche provoquent une erreur technique contrôlée. Les codes externes
restent à confirmer avec les équipes.

`ManifestPanKeys` implémente `VerifiedPanHmacKeys` et fournit également
le matériel AES pour l'attribution. Le résolveur vérifie la liaison AES
de la politique sans déchiffrer de PAN. La vérification Ed25519 utilise
une clé publique distribuée indépendamment du montage. Le manifeste lie
l'environnement et la génération à chaque triplet usage, UUID, contrôle.
V26 impose une deuxième vérification, contre un registre PostgreSQL
append-only. Le rôle applicatif accède uniquement à une fonction de
comparaison booléenne. Un manifeste valide et ses fichiers modifiés
ne peuvent pas réattribuer un UUID enregistré.

### Infrastructure de transition V27

V27 démarre avec l'admission d'émission fermée. L'attribution prend un
verrou partagé sur la politique V24 et vérifie sa génération et la porte
d'admission avant de générer un candidat. Les insertions SQL de cartes,
protections et empreintes passent par la même garde. Un trigger différé
exige la protection et tous les alias obligatoires au commit de chaque
nouvelle carte. Les inserts directs ne permettent donc ni d'émettre
pendant la suspension ni de commiter une carte incomplète. La base vérifie
la présence et l'unicité des alias. La vérification du matériel et le
calcul correct des empreintes restent du ressort des composants vérifiés.

L'opérateur ferme ou rouvre la porte avec `pan_set_issuance`. Fermer
attend l'achèvement des transactions qui détiennent le verrou partagé.
`pan_transition_hmac` exige cette porte fermée et une génération attendue.
Elle active un nouveau secondaire en gardant le primaire, ou revient à
une politique simple en promouvant le secondaire ou en conservant le
primaire. La couverture du primaire cible est vérifiée sur **toutes**
les cartes dans la transaction de transition sous verrou exclusif, après
son acquisition en READ COMMITTED. Le trigger de politique impose aussi
ces contrôles sur les UPDATE administratifs directs. V27 ne modifie pas
les paramètres AES dans une transition HMAC. Une génération neuve avec
les mêmes versions permet de remplacer l'ancre de confiance. Le propriétaire de la
politique peut encore remplacer exclusivement l'AES lors d'une
restauration, porte fermée, sous une nouvelle génération, avec la
couverture HMAC vérifiée et les mêmes versions HMAC. La résolution continue de
lire V24 et reste indépendante de la porte d'émission.

Le DBA accorde uniquement EXECUTE sur `pan_set_issuance(uuid,boolean)`,
`pan_transition_hmac(uuid,uuid,uuid,uuid)` et
`pan_clear_rotation_incident(uuid,uuid)` au groupe de transition. Un
groupe distinct pour le futur worker reçoit EXECUTE uniquement sur
`pan_lock_backfill(uuid)` et `pan_report_rotation_incident(uuid,uuid)`.
La première fonction conserve un verrou partagé en transaction et retourne
l'UUID secondaire autorisé. V27 n'accorde au worker ni lecture des PAN
chiffrés ni insertion d'alias. Les comptes de transition et de worker
reçoivent CONNECT et USAGE sur le schéma selon les besoins, sans héritage
des rôles Flyway, applicatif ou de provisionnement des clés.

Après rollback d'un lot défectueux, signaler l'incident dans une
**nouvelle transaction** avec la génération du lot et un UUID d'incident.
La base conserve le premier incident ouvert et ferme l'émission. Une
génération qui n'est plus active ne peut pas ouvrir un incident sur la
nouvelle politique. Après correction et validation de l'opérateur,
acquitter l'UUID exact via `pan_clear_rotation_incident`. L'acquittement
laisse l'émission fermée. Réexaminer la couverture et vérifier la
configuration des instances avant la réouverture explicite. Configurer
des délais de verrou pour les commandes d'exploitation et ne pas activer
le partagé avant validation du socle.

### Rattrapage manuel V28

Maintenir l'émission suspendue de l'activation de V1+V2 jusqu'au contrôle
de couverture et à la promotion de V2. Le worker ne s'exécute pas à la
demande d'une API et ne possède aucun scheduler. Un déclenchement manuel
traite au plus un lot. Fixer `PAN_BACKFILL_ENABLED=true` uniquement dans
l'environnement de l'exécution isolée et utiliser le point d'entrée
`ma.cartati.issuer.card.security.PanBackfillWorker`. Exemple depuis
`issuer-core-service`, après provisionnement de la base de test ou isolée :

```powershell
mvn spring-boot:run '-Dspring-boot.run.main-class=ma.cartati.issuer.card.security.PanBackfillWorker'
```

Fournir hors du dépôt `PAN_BACKFILL_JDBC_URL`, `PAN_BACKFILL_DB_USER`,
`PAN_BACKFILL_DB_PASSWORD`, `PAN_BACKFILL_KEY_DIRECTORY`,
`PAN_BACKFILL_TRUST_KEY`, `PAN_BACKFILL_ENVIRONMENT` et
`PAN_BACKFILL_GENERATION`. Le répertoire et l'ancre suivent les deux
canaux de confiance existants. Le manifeste signé de cette génération
doit inclure les clés AES historiques nécessaires et les deux versions
HMAC actives. `PAN_BACKFILL_BATCH_SIZE` est bornée de 1 à 100 et vaut 25
par défaut pour limiter le temps de verrouillage et le nombre de buffers
chiffrés chargés en développement. Elle ne constitue pas un seuil du CDC.

Le DBA accorde au rôle worker distinct CONNECT et USAGE sur le schéma,
et EXECUTE uniquement sur les fonctions V28
`pan_reserve_backfill_batch(uuid,uuid,integer)`,
`pan_load_backfill_batch(uuid,uuid)`,
`pan_insert_backfill_alias(uuid,uuid,uuid,uuid,bytea)`,
`pan_complete_backfill_batch(uuid,uuid)`,
`pan_fail_backfill_batch(uuid,uuid)` et sur la comparaison V26
`matches_pan_key_binding(uuid,text,text,bytea)`. Aucun SELECT général,
droits de mise à jour ou de suppression ni pouvoir d'acquittement.
Les permissions V27 du rôle de transition et celles d'Issuer Core
restent inchangées. Flyway possède les fonctions V28. Révoquer les droits
PUBLIC et ne pas réutiliser le compte Flyway pour le worker.

Une connexion dédiée non poolée tient un verrou consultatif PostgreSQL
pendant la réservation, le traitement et, après rollback, le signalement.
Chaque fonction d'écriture vérifie aussi ce verrou au niveau transactionnel.
La réservation persiste la génération et les UUID des cartes, sans données
cryptographiques. La base refuse le traitement dans la transaction qui
crée la réservation. Le traitement reprend la politique sous verrou
partagé, verrouille les protections du lot, vérifie l'AES historique,
déchiffre et valide le PAN, puis vérifie V1 avant d'ajouter V2. Il ne
réserve aucun nonce. La clôture du lot et les inserts V2 doivent
commiter ensemble, y compris si les fonctions SQL sont appelées directement.

`COMPLETED` autorise une nouvelle invocation. `NO_BATCH` signifie
uniquement qu'aucun lot n'a été réservé, y compris avec SKIP LOCKED.
Seule la bascule V27 vérifie la couverture de toutes les cartes sous
verrou exclusif. `BUSY` indique qu'une autre session détient le verrou.
`INCIDENT` indique que le lot a été annulé et l'incident commité avec
son UUID de lot. Vérifier la cause par une procédure restreinte, puis
faire acquitter l'UUID exact par l'opérateur. `RECOVERY_REQUIRED`
impose de vérifier l'état du lot et la configuration avant de relancer.
Une interruption laisse le même lot réservable. Elle ne libère pas la
bascule ni la réouverture. La reprise prend la place de l'ancienne
session seulement une fois son verrou libéré. Aucun délai n'expire un lot
ou un incident automatiquement.

La validation technique utilise PostgreSQL isolé. L'accès aux clés
historiques, la disponibilité pendant la restauration, l'inventaire
indépendant et la confidentialité des journaux jusqu'au collecteur
restent des conditions d'exploitation. Conserver les empreintes
historiques et les protections AES. Ne pas activer le partagé.

### Préparation isolée des clés et du manifeste

La personne 1 de l'équipe C détient la clé de signature locale et
provisionne le registre via un compte opérateur séparé. Préparer hors
du dépôt trois emplacements à ACL distinctes pour la clé privée de
signature, les fichiers opérationnels et les copies de sauvegarde
protégées. Distribuer la clé publique par la configuration de confiance,
hors du répertoire monté. Préparer chaque version une seule fois et
générer des clés AES et HMAC indépendantes de 32 octets avec un CSPRNG
(`openssl rand -out <fichier> 32`). Ne jamais relever leur contenu.

Le manifeste `manifest.txt` est en ASCII avec LF final. Sa première ligne
est `CARTATI PAN KEYS 1`, suivie de `environment <nom>` et
`generation <uuid>`, puis d'une ligne `<aes|hmac> <uuid> <contrôle hex minuscule>`
par clé. Un UUID ne peut apparaître qu'une fois. Le contrôle est
SHA-256 calculé sur la chaîne ASCII concaténant les lignes
`CARTATI/PAN/KEY-BINDING/1`, environnement, usage et UUID, chacune terminée
par LF, suivies des 32 octets de la clé binaire. Ce contrôle suppose
des clés aléatoires de haute entropie. L'authenticité est fournie
par la signature Ed25519 et le registre indépendant.
Calculer et transférer ces valeurs par fichiers protégés, avec des
paramètres SQL liés. Ne pas les afficher ni les inclure dans une commande
enregistrée dans l'historique du shell.

Sur le poste de signature uniquement, utiliser `openssl genpkey -algorithm
ED25519 -out <clé-privée>` puis `openssl pkeyutl -sign -rawin -inkey
<clé-privée> -in manifest.txt -out manifest.sig`. L'ancre attendue est le
SPKI DER de la clé publique encodé en Base64 sur une ligne. L'export peut
être obtenu avec `openssl pkey -in <clé-privée> -pubout -outform DER` suivi
de l'encodage Base64. Le montage contient uniquement le manifeste signé
et les fichiers `aes-<uuid>.key` et `hmac-<uuid>.key`.

Appliquer les migrations jusqu'à V28 avec Flyway sur la **base isolée**
pour les tests de rattrapage.
Le DBA provisionne
un compte opérateur sans héritage depuis le compte Flyway ni depuis
le compte applicatif. Il lui accorde CONNECT sur la base et USAGE sur
le schéma si nécessaire, puis uniquement
`GRANT INSERT ON public.pan_key_bindings TO issuer_core_pan_operator`.

### Vérification CVV interne

V30 étend le manifeste signé et le registre avec l'usage `cvv`.
L'opérateur génère du matériel 256 bits indépendant et le distribue par
fichier protégé `cvv-<uuid>.key` avec son entrée dans le manifeste signé.
Une instance vérifie le fichier et le registre avant tout usage. Les clés
CVV historiques doivent rester disponibles tant qu'une carte correspondante
doit pouvoir être vérifiée. Le propriétaire Flyway ou le DBA autorisé
provisionne la ligne unique de `card_cvv_policy` avec l'UUID enregistré de
l'environnement. Préparer tous les manifestes et fichiers avant de changer
cette ligne. Les instances dépourvues de la version active refusent l'émission.
L'application ne dispose que de la lecture des associations et du droit
d'exécuter la fonction d'association contrôlée. Le verrou de la politique
est conservé jusqu'à la fin de l'émission.

`CardVerificationService.verify` résout le PAN puis vérifie le code avec
la version liée à la carte. La résolution doit être activée pour cet appel.
Fournir des buffers temporaires ASCII pour le PAN et le CVV, ainsi que le
mois d'expiration. Les buffers sont effacés par le service. Le résultat
positif contient uniquement l'UUID de la carte. Le binôme doit recontrôler
l'état métier dans la transaction d'autorisation. La limitation distribuée
des tentatives, par carte et par appelant, est obligatoire avant le
raccordement. Les réponses externes doivent éviter de révéler la cause
précise du refus. Aucune remise sécurisée au titulaire n'est fournie ici.

### Remise au titulaire — activation en attente

- `POST /api/cards/{id}/sensitive-details/requests` crée une demande et
  retourne `201` avec `requestId` et `expiresAt` en UTC.
- `POST /api/cards/{id}/sensitive-details/requests/{requestId}/consume`
  reçoit uniquement `password` et retourne `200` avec `pan`,
  `expirationDate` et `cvv`. Le numéro de téléphone vient du profil authentifié.
  Les deux réponses utilisent `Cache-Control: no-store` et le frontend efface
  l'affichage après 30 secondes.
- Réponses : `401` pour un Bearer invalide, `403` pour un rôle ou une
  réauthentification refusés, `404` uniforme pour carte inconnue ou hors
  périmètre, `409` pour une demande inutilisable ou une carte inéligible,
  `429` pour la limite d'essais et `503` si une dépendance est indisponible.
- Le verrou de la source doit précéder la relecture de la carte. La consommation
  et l'audit doivent être atomiques. Si la réponse est perdue après le commit,
  le client doit ouvrir une autre demande. Aucun rejeu de la réponse sensible.

Le client d'intégration peut confirmer un nouveau login du même CLIENT actif
via User Service. Il exige HTTPS par défaut. L'exception
`issuer.card.reveal.allow-isolated-http` est réservée aux essais de développement
isolés et vaut `false` par défaut. Les routes et leur publication Swagger
sont conditionnées par `issuer.card.reveal.enabled`, désactivé par défaut.
L’activation exige PostgreSQL, la configuration cryptographique vérifiée,
la validation du socle et un test réel avec User Service. Les métadonnées des
demandes et des tentatives restent en base. Une politique de rétention doit
être convenue avant un déploiement partagé.
Le fournisseur HMAC logiciel est réservé aux données fictives CARTATI.

### Émission prépayée

`POST /api/cards/prepaid` est réservé à AGENT et partage l'activation
du module cryptographique avec l'émission classique. L'en-tête
`Idempotency-Key` est obligatoire. Le corps contient `clientId` (UUID
canonique) et `identificationLevel` (ANONYMOUS ou VERIFIED, contrôlé côté
serveur). Réponse 201 avec PAN masqué et niveau historique. Le compte
classique et la référence opaque sont omis.

La demande canonique contient uniquement l'UUID du titulaire et le niveau
déclaré, dans le périmètre agent/opération/clé. La réponse mémorisée est
la projection masquée du contrat, sans version de clé ni identifiant
interne de provision. V31 ajoute l'unicité PostgreSQL des prépayées non
clôturées par titulaire et contrôle que la provision appartient à ce
titulaire. Un doublon renvoie `409 PREPAID_CARD_ALREADY_EXISTS`. Une
incohérence de niveau renvoie `400 INVALID_REQUEST` et un rejet d'identité
renvoie `409 IDENTITY_REJECTED`.

`POST /api/cards/{id}/recharges` permet à un AGENT de verser des espèces
simulées. L'API exige une clé d'idempotence unique dans la requête, un
`operationId`, un montant entier positif en centimes et MAD. Le résultat
201 contient `fundingSourceId` et le mouvement RECHARGE/CREDIT.
Le périmètre de la clé est agent + recharge + provision. La demande
canonique contient montant, devise et `operationId`. Le journal de
recharge V32 est unique par provision et `operationId`. Le snapshot
contient seulement la date historique UTC. Une nouvelle clé peut être
associée au même succès uniquement pour le même agent et le même contenu.
V33 réserve la table à la lecture et à l'insertion pour l'application.

Pour l'autorisation, l'opposition et la clôture, préserver l'ordre de
verrouillage : identifier la source sans charger d'entité, verrouiller sa
racine sous READ COMMITTED, puis lire l'état mutable de la carte. Le crédit,
la recharge, RECHARGE/CREDIT, l'audit et l'idempotence valident ensemble.
La recharge utilise le solde comptable et ne consomme pas les plafonds de
paiement. Le contrôle du statut ou de l'identité du titulaire à la
recharge nécessiterait une règle métier distincte. La clôture par AGENT devra
contrôler les opérations en attente et les réservations, restituer le
solde avec une écriture dédiée puis clôturer carte et provision en
conservant leur historique. L'évolution de niveau passe par clôture et
réémission. Le binôme doit distinguer le plafond de la provision des
limites de consommation et de leurs compteurs monétiques.
Inscrire par requête paramétrée `INSERT INTO public.pan_key_bindings
(key_id, environment, key_usage, control_value) VALUES (?, ?, ?, ?)`.
La politique V24 est mise à jour séparément par son propriétaire selon
la procédure de bascule. Conserver un inventaire append-only des
associations hors des sauvegardes PostgreSQL restaurables.

Le fichier `compose.pan-local.yml` est un overlay opt-in destiné à une
base isolée déjà provisionnée. Le Compose standard garde l'attribution
et la résolution désactivées. L'overlay utilise un volume Docker externe
nommé `cartati-pan-cvv-dev` par défaut. `PAN_LOCAL_KEY_VOLUME` permet de
choisir un autre nom. Créer et remplir ce volume explicitement après
validation. Issuer Core le monte en lecture seule, sans copie automatique
depuis l'image. L'ancre publique vient de la configuration de confiance.
Le Compose standard nomme le conteneur Issuer Core et publie un port fixe.
Pour plusieurs conteneurs locaux, définir des noms et ports distincts
dans un déploiement isolé qui partage la même base et les mêmes artefacts
de confiance. Les tests multi-instances utilisent deux contextes et
deux pools indépendants sur un PostgreSQL commun.
`PAN_LOCAL_RESOLUTION_ENABLED` active explicitement le bean interne.

#### Redémarrage Docker sécurisé de l'Issuer Core

Avant le provisionnement initial, vérifier avec un fichier factice que
le montage expose des permissions Linux privées au processus Java.
Le montage en lecture seule ne retire pas les permissions de groupe
ou d'autres utilisateurs. Un fichier vu en `0777` est refusé par le
chargeur. Préparer le volume dans un conteneur d'administration isolé,
avec un répertoire `0700`, des fichiers de clés `0400` (ou `0600`)
et le propriétaire UID/GID effectivement utilisé par Java.
Refaire le contrôle si l'image ou l'utilisateur d'exécution change.
Garder la clé privée Ed25519 dans un répertoire de signature distinct,
hors dépôt, avec une ACL réservée à l'opérateur. Ne monter ni ce
répertoire ni la clé privée dans Issuer Core.

Une fois les associations et politiques provisionnées, garder l'émission
fermée au démarrage. Renseigner les paramètres `PAN_LOCAL_*` via la
configuration d'exploitation, puis recréer uniquement Issuer Core avec
`docker compose -f docker-compose.yml -f compose.pan-local.yml up -d --no-deps issuer-core-service`.
Utiliser une image déjà validée pour la version V44. Vérifier que le montage
est en lecture seule, que le service est UP et que les trois routes
d'émission figurent dans Swagger. La signature est vérifiée au démarrage.
La vérification du matériel opérationnel doit aussi être confirmée sans
émettre de carte lorsque les données de test doivent rester vierges.
Ouvrir l'émission uniquement après ces contrôles via la fonction
`pan_set_issuance` avec le rôle autorisé. La remise sensible et la
publication JWE restent désactivées.

Une signature, un format, un environnement ou une génération invalide
empêche le démarrage de ce profil. Une clé absente ou divergente bloque
l'opération au premier usage, avant réservation de nonce ou recherche
d'empreinte. Le matériel servi est construit à partir des octets déjà
vérifiés, sans relecture du fichier pour l'utiliser.

### Restauration et remplacement de l'ancre

Avant toute promotion ou restauration, fermer les accès en écriture
et en résolution. Comparer le registre restauré à l'inventaire indépendant.
Réimporter les associations manquantes à l'identique et refuser tout
conflit d'UUID. Sans inventaire fiable, maintenir l'arrêt. Ne jamais
réattribuer un UUID ni considérer une sauvegarde ancienne comme une
preuve de non-réutilisation. Appliquer aussi la procédure V24 de clé AES
neuve si la borne du compteur n'est pas prouvée. Un propriétaire de base
ou un superutilisateur peut désactiver les protections SQL. La copie
indépendante et la séparation des pouvoirs sont donc obligatoires.

Pour remplacer l'ancre Ed25519, suspendre les deux usages, générer une
nouvelle paire hors conteneur et préparer une nouvelle génération de
politique avec les mêmes UUID de clés. Signer le manifeste de cette
génération avec la nouvelle clé et distribuer l'ancre publique par le
canal indépendant. Basculer la politique, redémarrer toutes les instances
à partir de la configuration approuvée, vérifier les liaisons actives
et retirer l'ancienne ancre avant de rouvrir les accès. Conserver les UUID
et le registre. La personne responsable pour le partagé, la procédure de
révocation et le fournisseur hors développement restent à valider
avec le socle.

Les conditions avant émission restent la cohérence des clés entre instances,
la rotation complète et sa couverture, le dimensionnement du pool,
l'idempotence transactionnelle et la confidentialité des journaux PostgreSQL
jusqu'au collecteur.
Vérifier aussi les traces de paramètres Spring JDBC et la capture des
paramètres SQL par l'APM avant le raccordement opérationnel.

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

## Émission et autorisation des cartes virtuelles

`POST /api/cards/virtual` exige un CLIENT actif et vérifié et un compte
MAD actif dont il est titulaire. Swagger décrit `accountId`, `maxAmount`
en centimes, `singleUse`, `expiresAt` et l'option `allowedMerchantId`.
La demande canonique reprend uniquement ces champs. La réponse mémorisée
contient la projection masquée, dont la date civile et l'instant
d'expiration d'origine. Les instants sont restitués en UTC à la précision
de PostgreSQL. Un rejeu ne rallonge pas la fenêtre. La création ne
réserve aucun fonds et n'enregistre aucun mouvement.

Sous le verrou racine de FundingSource, l'autorisation devra contrôler
le statut du compte et de la carte, `expiresAt`, `singleUse`, le
commerçant autorisé, le budget restant, les plafonds journaliers et
mensuels et le solde disponible courant. Plusieurs cartes d'un même
compte peuvent avoir des budgets qui se recouvrent. Le budget constitue
une borne d'utilisation propre à la carte. Les fonds restent communs
au compte. Restent à arbitrer le moment de consommation d'un usage
unique, la transition USED, les courses entre autorisations et l'effet
d'une annulation, d'une capture ou d'un remboursement sur le budget.

La clôture et l'émission prennent le même verrou racine. Le contrôle
des cartes liées refuse la clôture si une CLASSIC ou une VIRTUAL reste
utilisable. Pour la VIRTUAL, la fin de cette fenêtre
est l'instant `expiresAt`. Le contrôle des opérations en attente
reste nécessaire avant d'exposer la clôture.

## Consultation des cartes

`GET /api/cards/me`, `GET /api/cards?clientId=…`, `GET /api/cards/{id}`
et `GET /api/cards/{id}/prepaid-balance` servent les métadonnées masquées
ou la provision. Les lectures restent disponibles indépendamment du
module cryptographique. Elles ne lisent ni protection PAN, ni version
CVV, ni empreinte. Pour la carte virtuelle, le statut est celui persisté
et `expiresAt` reste l'échéance effective. Le contrôle d'expiration
appartient à l'autorisation.

**Plafonds en attente.** `GET /api/cards/{id}/limits` exige
`dailyLimit`, `monthlyLimit`, `dailyUsed` et `monthlyUsed`.
CardLimitPolicy fournit les deux limites fixes. Le binôme doit fournir
une lecture cohérente de l'usage réel par carte dans les fenêtres
journalière et mensuelle convenues, et préciser le traitement des
réservations, captures et annulations. Les compteurs seront exposés
en centimes avec les limites de la politique attribuée.

**Historique en attente.** `GET /api/cards/{id}/operations` exige une
`OperationPage`. Le contrat prévoit `page` à partir de zéro et
`size` de 1 à 100, 20 par défaut. Le binôme doit fournir une
association durable entre la carte et la transaction monétique,
ainsi qu'une référence fiable entre la transaction et les écritures
de capture et de remboursement. Les recharges sont attribuables à
la carte prépayée par sa provision unique. L'historique à exposer
devra agréger ces sources avec un tri stable et une pagination globale,
en préservant le `transactionId` de A.

## Opposition définitive

`POST /api/cards/{id}/block` exige désormais le corps JSON
`{"reason":"LOST"}` et une occurrence d'`Idempotency-Key`. Les cinq
codes de motif sont documentés dans le contrat interne. Le frontend et
`Template-contract` doivent être synchronisés avant de déployer ce
changement. La portée de l'idempotence est acteur + opposition + carte
+ clé. Le motif est la donnée canonique, le résultat rejoué est la
projection masquée historique. Aucun PAN, CVV ou secret ne figure
dans la trace V36. V37 limite la mise à jour applicative aux colonnes
de statut et de version, avec une seule transition applicative autorisée
à ce stade, ACTIVE → BLOCKED. L'ajout de la transition USED par le moteur
monétique nécessitera une adaptation explicite de cette règle SQL qui
préserve l'irréversibilité de l'opposition.

L'autorisation doit acquérir le même verrou racine de FundingSource,
relire l'état de la carte et refuser une nouvelle opération si elle
est BLOCKED. La recharge applique déjà ce contrôle. L'opposition ne
libère pas les réservations existantes. L'arbitrage d'une autorisation
en attente, les captures ultérieures et les remboursements éligibles
doivent être coordonnés avec le binôme. Pour la clôture du compte,
les cartes opposées ne bloquent plus le contrôle des cartes liées.
Le contrôle des opérations en attente et les autres préconditions
de clôture continuent de s'appliquer.

## Clôture CLASSIC et VIRTUAL

`POST /api/cards/{id}/closure` utilise le rôle AGENT, le motif contrôlé
`CUSTOMER_REQUEST` ou `BANK_INITIATIVE`, et une clé d'idempotence par
agent, carte et opération. Le succès historique contient uniquement le
reçu masqué, avec `returnedAmount: 0`, MAD et sans `operationId`.
La demande canonique est le motif. Le compte et ses réservations
ne sont pas modifiés.

Le binôme doit fournir `CardPendingOperationCheck` par `cardId`, sous
le verrou racine de la source. Le résultat CLEAR doit reposer sur des
transactions attribuées à la carte et une définition validée des états
non finalisés. Les écritures concurrentes d'autorisation et de
finalisation doivent respecter ce verrou. L'absence de cet adaptateur
en production entraîne actuellement un 503 pour une nouvelle clôture.
Pour PREPAID, la même route clôture aussi la provision ACTIVE sans
réservation. Une provision BLOCKED est refusée. La restitution simulée
positive est journalisée en CLOSURE/DEBIT, avec le UUID de la carte
comme operationId stable et sans référence interbancaire. Le montant
historique en centimes et cet identifiant figurent dans le reçu. À zéro,
le reçu omet l'identifiant et aucun mouvement n'est créé. Aucun
remboursement tardif ne doit créditer ou rouvrir la provision clôturée.
Le traitement de ces cas, la destination des fonds et le rapprochement
des écritures restent à valider avec le binôme et les équipes concernées.
V38 conserve la trace et étend l'audit. V39 autorise la transition
vers CLOSED et conserve la protection contre la réactivation après
opposition ou clôture. V40 ajoute CLOSURE au journal et V41 étend la
transition aux prépayées et protège la provision clôturée. V42 vérifie
en fin de transaction l'équivalence entre carte prépayée CLOSED,
provision CLOSED et présence de la trace. Le contrôle lit la trace
avec les droits de son propriétaire, sans droit de lecture supplémentaire
pour le rôle applicatif. Une anomalie historique fait échouer la migration.
Synchroniser le contrat de cette seule route
avec le frontend et Template-contract avant intégration.
