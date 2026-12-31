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
- Correctif appliqué dans `fa1c5431` : déplacement de `modifier` au premier paramètre optionnel
  et remplacement des trois appels `Uri.parse` par `String.toUri()`.
- Le run `53045829318` a été annulé par le push suivant avant Lint et APK.

### Durcissement P0 — support runtime et profils

- Le composable vérifie maintenant `WebViewFeature.MULTI_PROFILE` avant tout accès à
  `ProfileStore`. Les appareils incompatibles disposent du formulaire de cookie manuel déjà
  localisé, sans retomber sur le profil WebView partagé.
- La composition est indexée par le nom du profil : un changement de compte recrée réellement la
  WebView, qui ne peut donc pas conserver le profil du compte précédent.
- La destruction de la WebView est attachée au callback `AndroidView.onRelease`; le nettoyage
  des cookies et du WebStorage reste lié à la durée de vie du profil.
- Ajout d'un test instrumenté Android vérifiant l'isolation des cookies entre deux profils,
  l'affectation effective d'une WebView au profil attendu et le nettoyage limité au préfixe
  du compte concerné.
- Le workflow exécute ce test sur le device virtuel Pixel 9 API 37 avant Lint et l'APK.
- Le run `53046234525` est le premier run qui inclut ce test ; résultat non encore disponible.

### Prochaine tranche

- Vérifier le résultat du workflow qui inclut les tests instrumentés, puis corriger tout échec.
- Compléter les tests de redirections, refus SSL et interruption du cycle.
- Introduire le contrat `ProviderConnector` qui réunit métadonnées, capacités, authentification,
  sessions et récupération des quotas ; raccorder les connecteurs existants au registre.
- Ajouter des limites de concurrence par fournisseur au rafraîchissement global tout en conservant
  la coalescence actuelle par compte.
- Étudier les adapters grand public Grok, Mistral / Le Chat, Claude et Gemini sans supposer
  d'endpoints non vérifiés.

### P1 — premier raccordement du registre de connecteurs

- Ajout de `ProviderConnector`, `ProviderConnectorMetadata`,
  `ProviderAuthenticationMethod` et `ProviderConnectorRegistry` dans `core:quota`.
- Chaque connecteur enregistré expose son identifiant persistant, son nom, ses méthodes
  d'authentification réellement disponibles et son `QuotaFetcher` de production.
- Les dix fournisseurs déjà implémentés sont enregistrés via leurs fetchers existants ; les
  identifiants distincts `muse` (Muse Code) et `muse-web` (Muse grand public) restent séparés.
- `QuotaFetchers` délègue maintenant la résolution des lectures de quotas au registre commun.
  Les appels existants restent compatibles, mais ne contournent plus le registre.
- Le registre permet l'enregistrement et le retrait indépendants, refuse les doublons et vérifie
  la cohérence entre identifiant stable, fournisseur et fetcher.
- Tests ajoutés pour les métadonnées et méthodes d'authentification par défaut, l'enregistrement,
  le retrait, les identifiants incompatibles et les doublons.
- Limitation explicite : cette tranche raccorde réellement la découverte et l'exécution des
  fetchers. Les opérations de cycle de vie d'authentification (initialisation, validation,
  déconnexion, restauration et révocation) restent encore dans `AuthMethods` / `CredentialProvider`
  et seront migrées sans remplacer leur stockage chiffré existant.

### P1 — premier moteur d'authentification par connecteur

- Ajout de `ProviderAuthConnector` et `ProviderAuthConnectorRegistry` dans `core:auth`.
- `AuthMethods.connectorRegistry(store)` construit les dix connecteurs à partir des flux réellement
  implémentés ; les méthodes annoncées sont dérivées du type de flux concret, y compris
  `muse` (Device Code) et `muse-web` (WebSession) qui restent distincts.
- Chaque connecteur expose le démarrage du flux existant, la persistance dans le `TokenStore`
  fourni, la restauration, la validation/actualisation via le `CredentialProvider` existant,
  et la suppression locale d'un seul compte.
- Aucun stockage parallèle n'est créé : le contrat délègue au `TokenStore` existant (dont
  l'implémentation Android est chiffrée) et conserve son contrôle de concurrence par révision.
- La suppression locale n'est pas présentée comme une révocation distante : aucun fournisseur
  ne dispose ici d'une opération de révocation vérifiée.
- Tests ajoutés pour la découverte des dix fournisseurs, les méthodes réellement disponibles,
  deux comptes Muse Web simultanés, la suppression isolée, le refus des collisions inter-fournisseurs
  sur un accountId et les identifiants de connecteur en doublon.
- Validation JVM/Android, Lint, instrumentation WebView et APK : en attente du prochain workflow
  sur le commit final de cette tranche ; aucun résultat n'est présumé.
- Limitation restante : les écrans et contrôleurs de connexion historiques appellent encore
  directement `AuthMethods`. Le registre est maintenant un point d'entrée opérationnel testable,
  mais le basculement des contrôleurs UI vers ce point d'entrée reste à effectuer. Les opérations
  de révocation distante, validation réseau des API keys et isolation WebView instrumentée restent
  à valider séparément.

### P1 — raccordement du moteur aux flux réels de l'application

- `DataGraph` construit un unique `CredentialProvider` pour le `TokenStore` chiffré, puis le
  partage entre le registre d'authentification et `AccountQuotaFetcher`. Les appels quota et
  les opérations du moteur réutilisent donc le même coalesceur/Mutex par compte.
- `AppGraph` injecte le registre dans `AuthSignInSteps`. La détermination du type de flux, le
  démarrage OAuth navigateur, Device Code et la conversion API Key / cookie Muse Web résolvent
  désormais leur méthode par le connecteur enregistré ; les flux ZCode/Cursor spécialisés et le
  mode distant conservent leurs chemins existants.
- `SignInManager` utilise le connecteur du fournisseur pour persister les nouvelles connexions,
  réauthentifier un compte existant et sauvegarder les connexions secondaires ZCode/Cursor.
  Les vérifications d'identité fournisseur, les tentatives CAS et la validation préalable des
  clés API restent en place.
- La déconnexion supprime via le connecteur la credential principale et les credentials liés,
  sans supprimer les autres comptes du même fournisseur. Les suppressions locales tolèrent une
  credential illisible afin qu'un ciphertext corrompu ne bloque pas la déconnexion.
- Les connecteurs acceptent maintenant une révision attendue explicite : le registre ne contourne
  pas les vérifications CAS et retourne un conflit pour laisser le gestionnaire retenter.
- Correction d'architecture : le registre partage exactement le même `CredentialProvider` que
  la lecture des quotas ; il ne crée pas un second jeu de verrous de rafraîchissement.
- Tests ajoutés dans `SignInManagerTest` pour l'utilisation effective du registre, la suppression
  isolée parmi deux comptes Claude et dans `AuthSignInStepsTest` pour la résolution du flux
  Device Code via le registre.
- Résultats de compilation et tests de cette tranche : en attente du workflow déclenché par le push ;
  aucun test n'est déclaré réussi avant retour CI.
- Limitation restante : les opérations de quota sont encore exposées par `core:quota` et leur
  exécution n'est pas encore entièrement regroupée dans le contrat commun `ProviderConnector`.
  La migration du moteur WebView et l'exécution instrumentée restent à poursuivre.

- Compatibilité source conservée : les nouveaux paramètres optionnels du `SignInManager` et de
  `AuthSignInSteps` sont placés avant leur paramètre lambda final afin de préserver les appels
  Kotlin existants avec trailing lambda.
- Le workflow Android exécute désormais aussi `:core:storage:testDebugUnitTest`, qui contient
  les tests du gestionnaire de connexion modifié.
- Le job Android active KVM avant le démarrage du managed device. Cela corrige la configuration
  runner identifiée dans les précédents logs d'émulateur ; l'instrumentation WebView reste activée
  et obligatoire.
- Ces changements CI sont poussés ; le résultat du workflow associé au dernier commit doit encore
  être récupéré. Les runs déclenchés par les commits intermédiaires ont été annulés par
  `cancel-in-progress` pendant les mises à jour successives et ne constituent pas une validation.

- Métadonnées Muse Web alignées dans les deux registres : `WebSession`, `ManualCookie` et
  `WebViewSession` sont déclarés, car les deux parcours sont réellement présents dans
  `ProviderWebSessionStep` (WebView AndroidX isolée ou saisie manuelle si MULTI_PROFILE absent).
- Correction d'isolation UI : le champ cookie manuel est maintenant mémorisé par `accountId`.
  Un changement de compte réinitialise donc la saisie et ne peut pas réutiliser le cookie tapé
  pour le compte précédent.


### Correction CI — tests KMP Android de core:storage

- Le run `53050521994` échouait avant l'exécution des tests : AGP/Kotlin signalait que
  `commonTest` existait sans tests hôte Android activés, puis Gradle ne trouvait pas
  `:core:storage:testDebugUnitTest`.
- Le plugin convention `KmpAndroidLibraryConventionPlugin` active désormais
  `withHostTest {}` sur la cible Android KMP. Cette compilation crée `androidHostTest`
  et inclut le source set `commonTest` dans son arbre de tests.
- Le workflow appelle les tâches KMP réelles : `:core:storage:jvmTest` et
  `:core:storage:testAndroidHostTest`. La première conserve l'exécution JVM rapide ;
  la seconde valide aussi la compilation/exécution de `commonTest` sur la cible Android.
- Les étapes Android app unit tests, instrumented WebView, Lint et APK restent obligatoires.
- Validation d'exécution : en attente du run GitHub Actions déclenché par ce commit.


### CI follow-up — échec d'assertion du registre d'authentification

- Le run `53051068649` a exécuté 209 tests de `:core:auth:jvmTest` et révélé une assertion incohérente dans `ProviderAuthConnectorTest`.
- Le test du registre attendait uniquement `WebSession` pour Muse Web, alors que le connecteur opérationnel déclare `WebSession`, `ManualCookie` et `WebViewSession` (mêmes capacités que le test unitaire du connecteur).
- L'assertion du registre a été alignée sur ces trois méthodes réellement exposées ; aucune suite ni capacité n'a été désactivée.
- Les rapports de tests `core/auth` et `core/quota` sont désormais inclus dans les artefacts CI, en plus de `core/storage`.
- Le run suivant doit confirmer la correction ; aucune validation verte n'est revendiquée avant son résultat.
