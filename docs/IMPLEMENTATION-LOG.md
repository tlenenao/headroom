# Journal d'implémentation

## 2026-12-31

- Ajout de `MuseWebUsageReader` (lecture seule de muse.ai) et de ses tests, d'après
  [Token Monitor](https://github.com/Javis603/token-monitor) (MIT, Copyright (c) 2026 Javis).
- Les tests JVM de `core:quota` et `:core:auth` sont dans le workflow Android APK (`0f786d62`).
- Workflow Android APK vert sur `0f786d62` (run 53026600561) : tests des connecteurs, tests de `:app`,
  lint de `:app` et APK de debug. Ce n'est pas `./gradlew check` complet : le workflow CI ne tourne que
  sur `main` et les pull requests.
- Correction du commentaire de `Provider.Muse` (`\\n` littéraux).
- Run 3 de la CI en échec avant ces changements, sans rapport publié ; cause non identifiée.
  Les runs suivants terminés (`16703388`, `0f786d62`) sont verts.
- Non compilé localement (dépôts Google et Maven inaccessibles).

### Intégration Muse Web — fournisseur et connexion WebView

- Ajout de `Provider.MuseWeb` avec l’identifiant persistant distinct `muse-web` ; `Provider.Muse` reste Muse Code et possède son propre logo.
- Ajout de `MuseWebQuotaFetcher` au registre commun : quota hebdomadaire et solde de rechargement sont reportés séparément.
- Ajout du type de credential `WebSession`. Le cookie est conservé dans le champ chiffré `accessToken` et n’a aucun refresher.
- Ajout d’une WebView Android avec profil AndroidX WebKit multiprofil, profil dérivé du compte, navigation HTTPS limitée à `muse.ai` et ses sous-domaines, extraction du cookie depuis le profil isolé et nettoyage des cookies / WebStorage à la sortie et au démarrage après un arrêt inattendu.
- Fallback de saisie manuelle si le multiprofil n’est pas pris en charge ; le parcours Hub précise que le cookie est transmis au Hub et nécessite HTTPS.
- Mise à jour des logos, couleurs, widgets, données de démonstration, faux contrôleur, écrans de connexion et page de comptes du Hub.
- Tests ciblés ajoutés pour le registre des fournisseurs et la classification des credentials. La CI Android est en cours de vérification.

- Correction CI : `AuthMethods.forProvider` ne couvrait pas `Provider.MuseWeb`, ce qui faisait échouer `:core:auth:compileKotlinJvm` avant les tests. La méthode de connexion Muse Web est maintenant explicitement enregistrée comme credential de session Web (la connexion réelle reste gérée par la WebView Android). Commit `031fc49`. La CI relancée par ce push doit confirmer la correction.
- Correction CI suivante : le workflow passait les tests des connecteurs mais échouait dans `:hub:accounts:compileKotlinJvm`, car `CredentialKind.WebSession` n'était pas pris en charge par l'export/import des comptes Hub. Ajout du type de transport `MovedSignIn.WEB_SESSION`, de ses conversions dans `MoveExport` et `MoveContent`, et de tests d'export ainsi que de transfert Hub chiffré. Commits `a89965f`, `8cf3254`, `48bf6b4`, `93a21f0`, `3ef1276`. Validation CI déclenchée par le dernier push.

### Première tranche du moteur générique — politique de sessions Web

- Constat de conception : le stockage, l'historique, les erreurs, le renommage, la suppression et la sérialisation des comptes sont déjà indexés par `accountId`, et non par fournisseur. Le moteur doit préserver ce modèle.
- Extraction d'une politique WebView réutilisable (`ProviderWebSessionPolicy`) : URL de départ HTTPS, liste blanche de domaines, contrôle de port, activation explicite de JavaScript / DOM storage et nom de profil propre à chaque compte.
- Muse Web est rebranché sur cette politique ; les règles de navigation et l'isolation du profil ne sont plus codées en dur dans le composable.
- Ajout d'une primitive de nettoyage des profils interrompus, paramétrée par préfixe fournisseur.
- Tests ajoutés pour les domaines autorisés, les domaines ressemblants, les schémas / ports refusés et l'isolation des noms de profils. Les tests de politique utilisent des chaînes simples pour rester exécutables sur la JVM sans dépendre des stubs Android `Uri`.
- Validation locale non exécutée dans cet environnement. Le résultat de la CI déclenchée par le push sera consigné après vérification.

### Prochaine tranche

- Extraire le composable WebView complet en composant générique configurable et ajouter des tests instrumentés Android du cycle de vie réel des profils.
- Introduire le contrat `ProviderConnector` qui réunit métadonnées, stratégies d'authentification, capacités de session et lecteur de quotas, puis faire consommer ce registre par les chemins de connexion et de synchronisation.
- Ajouter des limites de concurrence par fournisseur au rafraîchissement global ; conserver la coalescence actuelle par compte.
- Vérifier sur appareil réel les cookies, redirections OIDC et réponses d'expiration de Muse Web.
- Étudier ensuite les adapters grand public Grok, Mistral / Le Chat et Claude sans supposer d'endpoints non vérifiés.

Ensuite : Grok grand public.
