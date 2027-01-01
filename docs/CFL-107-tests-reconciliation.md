# CFL-105 — Vérification du rapprochement

Depuis la racine du dépôt, avec Java 21, Maven, Python 3 et Docker démarré, exécuter dans PowerShell

```powershell
mvn -B -pl reconciliation-service "-Dapi.version=1.44" "-Dreconciliation.postgres.tests=true" "-DfailIfNoTests=true" test
if ($LASTEXITCODE -eq 0) { python scripts/check-reconciliation-tests.py }
```

Testcontainers démarre un PostgreSQL isolé. Les rapports Surefire se trouvent dans
`reconciliation-service/target/surefire-reports`. Le contrôle CI vérifie sept suites
et quatre scénarios PostgreSQL obligatoires. Un rapport requis absent, vide, en erreur
ou contenant un test ignoré bloque la publication Docker.

## Parcours vérifiés dans ReconciliationPostgresTests

- **Import et rapprochement** — Le fichier fictif contient une capture de 10 000 centimes
  et deux remboursements de 2 500 et 7 500 centimes. Le journal C omet le deuxième
  remboursement. Après validation du fichier, le batch doit identifier deux paires
  conformes et un écart. Le net B vaut 0, le net C vaut 7 500 et la différence C − B vaut 7 500.
- **Résolution et rejeu** — La résolution administrative conserve une preuve unique.
  Rejouer la résolution, l’import et le lancement conserve le rapport historique
  et évite une deuxième lecture du journal.
- **Annulation transactionnelle** — Une deuxième insertion du rapport provoque
  une violation d’unicité après écriture. Aucun résultat, écart ou rapport de cette
  tentative ne doit subsister. Une nouvelle tentative doit réussir.
- **Concurrence et indisponibilité** — Les résolutions concurrentes ne créent
  qu’une preuve. Un échec du moteur doit rester visible comme exécution en échec.

## Limites

Le parcours utilise MockMvc et PostgreSQL réel. Les identités Switch et ADMIN,
le décodage du fichier et l’accès au journal Issuer Core sont simulés dans ce parcours.
Les contrôles d’intégrité et le client HTTP ont aussi leurs propres tests.
La validation interéquipes reste à faire avec le Switch, le mécanisme
d’authentification du socle et les horaires de clôture convenus.
Ces tests ne changent pas l’activation du moteur en dehors des tests.
