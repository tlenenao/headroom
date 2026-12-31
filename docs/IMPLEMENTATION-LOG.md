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
- Ajout d'une WebView Android utilisant AndroidX WebKit multiprofil, profil dérivé du compte,
  navigation HTTPS limitée à `muse.ai` et ses sous-domaines, extraction des cookies du profil
  et nettoyage à la sortie et au démarrage après interruption.
- Ajout du transport `MovedSignIn.WEB_SESSION` pour l'export/import Hub chiffré.
- Extraction de `ProviderWebSessionPolicy` : URL HTTPS, liste blanche d'hôtes, contrôle du port,
  activation explicite de JavaScript / DOM storage et nom de profil par compte.
- Les tests JVM de politique couvrent les domaines autorisés, les domaines ressemblants,
  les schémas / ports refusés et la distinction des comptes `a/b` et `ab`.

### Validation CI — run 53043731972

- Branche vérifiée : `feature/consumer-ai-subscription-monitoring`.
- SHA contrôlé : `270ba1974e08b7c5e351be73732eca9eab4032eb`.
- Tests connecteurs : réussis.
- Tests unitaires Android : réussis.
- Android Lint : échec avec quatre erreurs dans `ProviderWebSessionStep.kt` :
  `ModifierParameter` (paramètre modifier après les paramètres optionnels) et trois occurrences
  de `UseKtx` (`Uri.parse` au lieu de `String.toUri()`).
- Build APK non exécuté car Lint a échoué.
- Correctif appliqué : déplacement de `modifier` au premier paramètre optionnel et remplacement
  des trois appels `Uri.parse` par l'extension Android KTX `toUri()`.
- Le run précédent ne valide donc pas encore le build APK ni le comportement instrumenté.

### Prochaine tranche

- Vérifier les capacités réelles de `WebViewFeature.MULTI_PROFILE` sur les WebView installées,
  puis compléter les tests instrumentés du cycle de vie, de l'isolation des cookies et du nettoyage.
- Introduire le contrat `ProviderConnector` qui réunit métadonnées, capacités, authentification,
  sessions et récupération des quotas ; raccorder les connecteurs existants au registre.
- Ajouter des limites de concurrence par fournisseur au rafraîchissement global tout en conservant
  la coalescence actuelle par compte.
- Vérifier sur appareil réel les cookies, redirections et réponses d'expiration de Muse Web.
- Étudier les adapters grand public Grok, Mistral / Le Chat, Claude et Gemini sans supposer
  d'endpoints non vérifiés.
