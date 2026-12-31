# CFL-76 — Autorisation des paiements

Le Switch appelle `POST /api/authorizations` avec les en-têtes obligatoires
`Idempotency-Key` et `X-Correlation-ID`. Le Switch signe un JWT technique HS256
pour chaque appel et le transmet dans `Authorization: Bearer <JWT>`.

## Authentification du Switch

La vérification est locale dans Issuer Core. Une signature valide est exigée
avant le contrôle des claims. Toutes les valeurs suivantes doivent correspondre.

| Claim | Valeur |
| --- | --- |
| `iss` | `cartati-switch` |
| `sub` | `transaction-routing-service` |
| `aud` | `issuer-core-service` |
| `role` | `ROLE_SWITCH` |
| `token_type` | `SERVICE` |
| `exp` | Obligatoire, durée maximale de 300 secondes depuis `iat` ou durée restante maximale si `iat` absent |

Une requête sans jeton valide reçoit HTTP 401. Un JWT utilisateur signé et
non expiré reçoit HTTP 403. Le filtre ne délègue jamais ces appels à User Service.
Il protège les routes POST d'autorisation, capture, reversal et remboursement
et la lecture GET de la clé de chiffrement. La publication de cette clé reste
soumise à ses options d'activation. Le contrat B-C indique `/reversal` alors
que le message de B mentionne `/void`. Aucun alias n'est exposé.

Docker Compose transmet `JWT_SECRET` à Issuer Core. Sans clé, les appels
techniques sont refusés. Une clé configurée doit faire au moins 32 octets.
Le mode par défaut utilise les octets UTF-8 du secret. Si B décode le secret
en Base64, régler `ISSUER_SWITCH_JWT_ENCODING` sur `BASE64` après confirmation.
Ne jamais transmettre la clé ni un jeton dans un ticket ou un journal.
La clé symétrique partagée implique que tous ses détenteurs peuvent signer
des jetons techniques. Prévoir une clé dédiée avec B et le socle.
Les tests à clé fictive doivent être complétés par un appel réel depuis B.

## Parcours traités

| Canal | Identification de la carte | Après les contrôles bancaires réussis |
| --- | --- | --- |
| `ONLINE` | Enveloppe JWE, identifiant de clé, BIN et quatre derniers chiffres | `EN_ATTENTE` avec `OTP_REQUIRED`, sans réservation. La suite relève de CFL-77. |
| `TERMINAL` | Même mécanisme JWE | `AUTORISEE` et réservation |
| `MOBILE_WALLET` | B transmet la référence de l'émetteur dans `cardReference`, au format UUID | `AUTORISEE` et réservation |

Le montant reçu est un entier en centimes. La conversion en MAD est exacte.
Une autorisation réserve le montant sur la source de financement et dans les
deux périodes de plafond. Le solde comptable reste inchangé jusqu'à la capture.
Une carte prépayée utilise sa provision propre.

## Calendrier des plafonds

L'équipe C a validé le calendrier suivant dans `application.yml`.

| Propriété | Valeur attendue |
| --- | --- |
| `issuer.payment.calendar.zone` | `Africa/Casablanca` |
| `issuer.payment.calendar.cutoff` | `00:00` |

La période inclut le début et exclut la fin. Le mois change au début du
premier jour du mois civil à minuit au Maroc. Les instants restent stockés en UTC.
Sans calendrier, le contrôleur renvoie HTTP 503 pour une demande authentifiée
et valide. Les valeurs UTC des tests servent uniquement aux données fictives.

## Décisions et rejeux

Une décision bancaire est renvoyée en HTTP 200, y compris un refus.
Les contrôles de CFL-76 produisent `CARD_BLOCKED`, `CARD_EXPIRED`,
`INSUFFICIENT_FUNDS` et `LIMIT_EXCEEDED`. Les trois autres motifs communs
restent disponibles pour les contrôles correspondants. Aucun des six motifs
supplémentaires proposés dans le brouillon C n'est utilisé.

L'opération conserve le `transactionId` de A. La demande canonique comprend
ce dernier, le montant, la devise, le commerçant, le canal et l'UUID interne
de la carte résolue. Seule l'empreinte de cette représentation est persistée
avec la réponse de décision, sans enveloppe JWE, données de carte ni OTP.
Le même Switch retrouve sa décision initiale avec une nouvelle clé si les
données correspondent. Un changement de contenu donne HTTP 409. Le rejeu ne
modifie ni la réservation ni l'état courant d'une transaction annulée.

## Libération d’une réservation existante

`FundReservationService.releaseForCancellation` verrouille le `transactionId`, puis la source
de financement. Il vérifie que la réservation correspond au montant et à la source du paiement.
Dans une même transaction, le paiement passe de `AUTORISEE` à `ANNULEE`, la réservation de
`ACTIVE` à `RELEASED`. Le service libère le montant sur la source et sur les plafonds journalier
et mensuel de la date d’autorisation. Le solde comptable reste inchangé.

Si un compteur manque, la transaction entière est annulée. Un second appel pour une réservation
déjà libérée ne modifie aucun solde. Cette opération interne ne traite ni les annulations
anticipées ni les paiements en attente d’OTP. L’arbitrage entre capture et annulation
concurrentes reste à valider avec le Switch.

## Carte virtuelle à usage unique

Une première réservation bloque toute nouvelle autorisation, même si le compte
et le budget permettent un second achat. La carte reste ACTIVE. Une attente
OTP sans réservation ne consomme aucun usage. [CFL-77](CFL-77-otp.md) refait ce contrôle
sous le verrou de la source avant de réserver. Un rejeu restitue la décision initiale.

La capture intégrale fait passer la carte à USED au commit PostgreSQL (V51).
CFL-78 devra enregistrer dans la même transaction le débit de capture,
le paiement CAPTUREE et la réservation CAPTURED. Une annulation avant capture
avec libération effective de la réservation laisse la carte réutilisable si
elle reste éligible. Un remboursement après capture ne la réactive pas.
Un achat distinct sur une carte réservée ou consommée retourne HTTP 409
avec le code technique CONFLICT, sans ajouter de motif de refus bancaire.

## Budget des cartes virtuelles réutilisables

Sous le verrou du compte, chaque autorisation contrôle le budget propre à la
carte sur toute sa durée de vie. Le montant engagé comprend les réservations
actives et les captures diminuées des remboursements enregistrés pour chaque
achat. Une capture ne compte qu'une fois. Une annulation restitue le montant
après libération de la réservation. Les remboursements ne peuvent pas rendre
plus que la somme capturée. Les plafonds bancaires restent distincts.

Avec un budget initial de 800 DH, une capture de 600 DH laisse 200 DH.
Un remboursement de 150 DH porte le disponible à 350 DH. Si un autre achat
réserve ces 350 DH, le dernier remboursement de 450 DH rend 450 DH disponibles.

## Réponses aux cas particuliers

Après identification de la carte, si une annulation anticipée précède la
première autorisation, la réponse est HTTP 200 avec `ANNULEE` et le motif du
reversal. Aucune réservation ni nouvelle transaction de paiement n'est créée.
Une décision initiale déjà enregistrée reste prioritaire en cas de rejeu.

Une carte introuvable ou clôturée entraîne HTTP 404 avec l'erreur générique
`NOT_FOUND`. Le vérificateur de carte peut aussi renvoyer un résultat vide
pour des données qui ne correspondent pas à la carte. Le contrôleur donne
alors la même réponse sans révéler le détail du contrôle. Une enveloppe JWE
mal formée ou un UUID de wallet invalide entraîne HTTP 400.

## Cas à valider avec les équipes

- Confirmer avec B les réponses HTTP ci-dessus. Les restrictions de commerçant
  et de budget sont contrôlées, mais leur code de refus reste à convenir.
- La vérification JWE existante exige un BIN de huit chiffres, alors que le
  schéma externe en accepte six à huit. B et C doivent confirmer le format transmis.
