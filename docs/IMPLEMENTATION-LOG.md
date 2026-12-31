# Journal d'implémentation

## 2026-12-31

- Ajout de `MuseWebUsageReader` (lecture seule de muse.ai) et de ses tests, d'après
  [Token Monitor](https://github.com/Javis603/token-monitor) (MIT, Copyright (c) 2026 Javis).
- Les tests JVM de `core:quota` et `core:auth` sont dans le workflow Android APK (`0f786d62`).
- Workflow Android APK vert sur `0f786d62` (run 53026600561) : tests des connecteurs, tests de `:app`,
  lint de `:app` et APK de debug. Ce n'est pas `./gradlew check` complet : le workflow CI ne tourne que
  sur `main` et les pull requests.
- Correction du commentaire de `Provider.Muse` (`\n` littéraux).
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

### Prochaine tâche : durcir et valider Muse Web

- Tests Android instrumentés du cloisonnement des profils, du nettoyage à l’annulation et à la reconnexion, de la capture des cookies et du comportement quand MULTI_PROFILE n’est pas supporté.
- Vérifier sur appareil réel le parcours Muse, les redirections OIDC, les cookies effectivement nécessaires et les réponses 401 / 403.
- Ajouter un test d’intégration de `MuseWebQuotaFetcher` couvrant le quota hebdomadaire, le solde de rechargement et l’expiration de session.
- Vérifier les flux Hub, notamment le chiffrement au repos et l’absence de cookie dans les logs / pages de diagnostic.

Ensuite : Grok grand public.
