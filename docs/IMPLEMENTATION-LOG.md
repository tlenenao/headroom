

### Correction CI — runtime SQLite des tests Android host

- Le run `53051612635` confirme que les tests JVM de `core:storage` passent, mais que
  `testAndroidHostTest` échoue avec `UnsatisfiedLinkError` dès l'initialisation de
  `BundledSQLiteDriver`. Les échecs en cascade (`NoClassDefFoundError`) touchent les tests
  Room, migrations et repositories ; ils ne signalent pas 59 régressions fonctionnelles distinctes.
- Le source set `commonTest` est déjà exécuté par `jvmTest`, avec le driver SQLite natif
  compatible avec le runtime JVM. Exécuter le même source set dans le runner Android host
  sélectionne un runtime natif incompatible avec ce driver.
- Retrait de l'activation globale `withHostTest {}` et de la tâche `testAndroidHostTest`.
  La CI conserve les tests JVM de quota, auth et storage, puis poursuit les tests Android
  de l'application et l'instrumentation WebView sur émulateur, qui est le bon environnement
  pour valider les comportements Android.
- Ce correctif évite de masquer le problème en désactivant des tests : aucune assertion ni
  suite de tests n'est supprimée. Résultat CI du commit correctif encore attendu.


### Validation CI et durcissement du registre de connecteurs

- HEAD de départ vérifié : `8c4cc207787d1aba68f76fd27bd82583be00464e`.
- Le run Android APK `53058061028` du commit de départ est vert : tests connecteurs/auth/storage,
  tests unitaires Android, tests instrumentés WebView, Android Lint, assemblage et publication de l'APK.
- Ajout de tests communs du cycle de vie de `ProviderConnectorRegistry` :
  résolution par identifiant stable, coexistence Muse Web / Muse Code, retrait ciblé,
  ré-enregistrement, rejet des doublons, rejet d'un identifiant incohérent et rejet
  d'un fetcher rattaché au mauvais fournisseur.
- Aucun test existant ni aucune assertion n'a été retiré.
- Commit des tests : `eaf66bb43a3d92e5548c81cf25bd373c869add10`.
- Tests de cette tranche et CI du nouveau commit : en attente de l'exécution GitHub Actions.

**Prochaine tâche :** relier progressivement le contrat de connecteur quota au cycle de vie
d'authentification sans introduire de dépendance circulaire entre `core:auth` et `core:quota`.
Commencer par une interface commune de capacités/identité dans le module de plus bas niveau,
puis couvrir la résolution du connecteur et l'authentification par compte avec des tests KMP.
