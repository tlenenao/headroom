# Journal d'implémentation

## 2026-12-31

- Ajout de `MuseWebUsageReader` (lecture seule de muse.ai) et de ses tests, d'après
  [Token Monitor](https://github.com/Javis603/token-monitor) (MIT, Copyright (c) 2026 Javis).
- À faire à la main : ajouter les tests JVM de `core:quota` et `core:auth` au workflow (droit « Workflows » manquant).
- Correction du commentaire de `Provider.Muse` (`\n` littéraux).
- Run 3 de la CI en échec avant ces changements, sans rapport publié ; cause non identifiée (logs non lisibles sans connexion).
- Non compilé localement (dépôts Google et Maven inaccessibles) ; ktfmt et detekt passent sur les
  deux nouveaux fichiers Kotlin.

### Prochaine tâche

1. Lire le log du run 3 et remettre la CI au vert.
2. `Provider.MuseWeb` (id `muse-web`, jamais `muse`), dans `core/model/.../Provider.kt`, puis les
   `when` de logo, palette, avatar, widget, auth, hub et `FakeSignInController`.
3. Connexion par WebView isolée par compte ; le Cookie va dans `EncryptedTokenStore`.
