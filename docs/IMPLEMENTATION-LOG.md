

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
