# Journal d'implémentation

## 2026-12-31

- Ajout de `MuseWebUsageReader` (lecture seule de muse.ai) et de ses tests, d'après
  [Token Monitor](https://github.com/Javis603/token-monitor) (MIT, Copyright (c) 2026 Javis).
- Les tests JVM de `core:quota` et `:core:auth` sont dans le workflow Android APK.
- Correction du commentaire de `Provider.Muse` (`\\n` littéraux).
- Intégration de `Provider.MuseWeb` avec l'identifiant persistant distinct `muse-web` ;
  `Provider.Muse` reste Muse Code et possède son propre logo.
- Ajout de `MuseWebQuotaFetcher` au registre existant : quota hebdomadaire et solde de
  rechargement sont reportés séparément.
- Ajout du type de credential `WebSession`, conservé dans le champ chiffré `accessToken`.
- Ajout du transport `MovedSignIn.WEB_SESSION` pour l'export/import Hub chiffré.
- Extraction de `ProviderWebSessionPolicy` : URL HTTPS, liste blanche d'hôtes, contrôle du port,
  activation explicite de JavaScript / DOM storage et nom de profil par compte.
- Les tests JVM de politique couvrent les domaines autorisés, les domaines ressemblants,
  les schémas / ports refusés et la distinction des comptes `a/b` et `ab`.

### Validation CI — run 53043731972

- SHA contrôlé : `270ba1974e08b7c5e351be73732eca9eab4032eb`.
- Tests connecteurs et tests unitaires Android : réussis.
- Android Lint : échec avec quatre erreurs dans `ProviderWebSessionStep.kt` :
  `ModifierParameter` et trois occurrences de `UseKtx`.
- Correctif appliqué dans `fa1c5431) : déplacement de `modifier` au premier paramètre optionnel
  et remplacement des trois appels `Uri.parse` par `String.toUri()`.
- Le run `53045829318` est en cours de validation du correctif ; aucune réussite Lint ou APK
  n'est revendiquée avant sa conclusion GitHub.

### Durcissement P0 — support runtime et profils

- Le composable vérifie maintenant `WebViewFeature.MULTI_PROFILE` avant tout accès à
  `ProfileStore`. Les appareils incompatibles disposent du formulaire de cookie manuel déjà
  localisé, sans retomber sur le profil WebView partagé.
- Ajout d'un test instrumenté Android vérifiant l'isolation des cookies entre deux profils,
  l'affectation effective d'une WebView au profil attendu et le nettoyage limité au préfixe
  du compte concerné.
- Le workflow exécute ce test sur le device virtuel Pixel 9 API 37 avant Lint et l'APK.
- Ces tests instrumentés ne sont pas encore exécutés : leur résultat dépend du prochain run CI.

### Prochaine tranche

- Vérifier le résultat du workflow qui inclut les tests instrumentés, puis corriger tout échec.
- Finaliser les tests de redirections, refus SSL, destruction de WebView et interruption du cycle.
- Introduire le contrat `ProviderConnector` qui réunit métadonnées, capacités, authentification,
  sessions et récupération des quotas ; raccorder les connecteurs existants au registre.
- Ajouter des limites de concurrence par fournisseur au rafraîchissement global tout en conservant
  la coalescence actuelle par compte.
- Étudier les adapters grand public Grok, Mistral / Le Chat, Claude et Gemini sans supposer
  d'endpoints non vérifiés.
