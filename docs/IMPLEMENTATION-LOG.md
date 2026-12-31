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

### Intégration Muse Web — première tranche

- Ajout de `Provider.MuseWeb` avec l’identifiant persistant distinct `muse-web` ; `Provider.Muse` reste Muse Code.
- Ajout de l’adaptation `MuseWebQuotaFetcher` au registre commun : quota hebdomadaire et solde de rechargement sont reportés séparément.
- Ajout du type de credential `WebSession`. Le parcours provisoire accepte un cookie de session saisi manuellement ; il est conservé dans le champ chiffré `accessToken` du stockage de credentials et n’a aucun refresher.
- Mise à jour des logos, couleurs, widgets, données de démonstration, écran de connexion, faux contrôleur et page de comptes du Hub.
- Ajout de tests ciblés de classification d’authentification, de registre et de contrôleur de démonstration.

### Prochaine tâche : connexion Muse Web par WebView

- Remplacer la saisie manuelle par une WebView Android avec un profil isolé par compte Muse Web ; ne jamais réutiliser le profil Chrome ni celui d’un autre compte.
- Extraire uniquement les cookies nécessaires au domaine Muse, les persister via le stockage chiffré, et ne jamais les exposer dans les logs, sauvegardes ou états UI.
- Ajouter ajout/reauth dédié, déconnexion effaçant le profil WebView correspondant, détection de session révoquée et reconnexion.
- Ajouter des tests de cloisonnement multi-comptes, d’expiration, de reconnexion et de non-fuite des cookies.
- Vérifier le support Hub : ne pas activer la saisie de cookies dans le Hub sans transport sécurisé et modèle de secret adapté.

Ensuite : Grok grand public.
