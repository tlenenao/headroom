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

### Prochaine tâche : intégrer Muse Web

`Provider.MuseWeb` (id `muse-web`, nom `Muse`) et toutes ses branches doivent arriver dans le même commit,
sinon les `when` exhaustifs ne compilent plus :

- `core/model` : `Provider.kt`, `ProviderLogo.kt`, `DemoData.kt` ;
- `core/designsystem` : `ProviderAvatar.kt`, `ProviderPalette.kt` ;
- `core/auth` : `AuthMethods.kt` (nouvelle méthode par session web) ;
- `core/quota` : un `QuotaFetcher` autour de `MuseWebUsageReader`, enregistré dans `QuotaFetchers.kt` ;
- `widget/ProviderStyle.kt`, `shared/SampleHeadroom.kt`, `app/signin/FakeSignInController.kt`,
  `hub/server/AccountPages.kt` ;
- les tests qui parcourent `Provider.entries`.

Ensuite : connexion par WebView avec un profil isolé par compte, Cookie dans `EncryptedTokenStore`,
session expirée et reconnexion. Puis Grok grand public.
