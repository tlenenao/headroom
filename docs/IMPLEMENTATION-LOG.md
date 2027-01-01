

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


### Intégration du registre runtime unifié des fournisseurs

- Ajout de `ProviderRuntimeConnector` et `ProviderRuntimeRegistry` dans `core:storage`.
  Chaque fournisseur est maintenant composé à partir de son connecteur d'authentification
  (sessions, persistance, validation/refresh) et de son fetcher de quotas opérationnel.
- Le registre refuse de publier un fournisseur si son connecteur auth ou son fetcher quota manque.
  Les identifiants stables restent ceux de `Provider.id`; aucune donnée de compte n'est fusionnée.
- `DataGraph` construit et expose un registre runtime unique, partagé par les opérations
  d'authentification et de récupération des quotas.
- `AccountQuotaFetcher` résout désormais ses fetchers via `ProviderConnectorRegistry`.
  Un constructeur de compatibilité conserve les appelants existants qui fournissent `QuotaFetchers`.
- Les flux spécifiques déjà opérationnels (OAuth, Device Code, API key, Muse Web WebView,
  ZCode et Cursor) restent délégués à leurs implémentations existantes.
- Tests ajoutés : couverture complète du registre, capacités Muse Web, et refus des registres
  incomplets côté auth ou quotas.
- Fichiers principaux : `ProviderRuntimeRegistry.kt`, `ProviderRuntimeRegistryTest.kt`,
  `AccountQuotaFetcher.kt`, `DataGraph.kt`.
- Commits de la tranche : `febd6e41`, `201fb369`, `a47707c8`, `d1441408`,
  `ca78eaee`, `cc5102a6`.
- La validation CI est volontairement différée à la fin de l'intégration, conformément à la
  séquence de travail en cours.

**Prochaine intégration :** faire passer les opérations de connexion, reconnexion, restauration
et déconnexion par le connecteur runtime de compte, puis généraliser le cycle de vie des sessions
et credentials secondaires sans exposer de secrets ni casser les sessions WebView.


### Intégration du cycle de vie des credentials au connecteur runtime

- `ProviderRuntimeConnector` expose maintenant les opérations réelles par compte :
  démarrage de l'authentification, persistance CAS, restauration, validation/refresh et suppression.
- `SignInManager` utilise prioritairement le registre runtime pour enregistrer les credentials,
  réauthentifier et déconnecter les comptes. Le chemin historique reste disponible pour les
  constructeurs/tests qui injectent encore directement le registre auth ou le TokenStore.
- `AccountQuotaFetcher` utilise le registre quota détenu par le runtime ; il conserve les
  enrichissements propres aux credentials secondaires ZCode et Cursor et les règles de reset.
- `DataGraph` injecte désormais le runtime dans `SignInManager` et dans le fetcher de compte.
- Test ajouté : deux sessions Muse Web du même fournisseur sont persistées, restaurées et supprimées
  indépendamment via le connecteur runtime.
- Fichiers : `ProviderRuntimeRegistry.kt`, `ProviderRuntimeRegistryTest.kt`,
  `SignInManager.kt`, `AccountQuotaFetcher.kt`, `DataGraph.kt`.
- Commits : `f88b042f`, `4de4b471`, `6dc8d88a`, `b47858ed`, `d6726e65`.
- Validation différée : tests/build/CI non lancés pendant la phase d'intégration.

**Prochaine tranche :** intégrer les credentials secondaires (ZCode/Cursor) dans le même contrat
de sessions liées, avec identité de compte parent, refresh ciblé, suppression atomique avec le
compte principal et tests d'isolation. Puis intégrer l'état d'activation/désactivation des comptes
au repository sans perdre l'historique ni les fenêtres de quota.


### Raccordement final du flux de validation des identifiants

- La validation réelle des clés API dans `SignInManager` passe maintenant par le fetcher exposé
  par le connecteur runtime, avant le stockage du secret. Le chemin de compatibilité historique
  reste disponible hors runtime.
- Les sign-ins secondaires ZCode et Cursor utilisent déjà le même chemin de persistance runtime
  par identifiant de credential dérivé ; leur suppression est également routée par le runtime
  lors du sign-out du compte parent.
- Le runtime est maintenant le point de résolution partagé pour : méthodes de connexion,
  persistance CAS, validation API key, restauration, refresh explicite, quotas et suppression.
- Test de cycle de vie multi-comptes ajouté sur deux sessions Muse Web du même fournisseur.
- Commit : `1ac445d444338d6afe100432586171c9df215a97`.
- Tests et CI toujours différés à la fin de la phase d'intégration, comme demandé.

**Prochaine tâche d'architecture :** retirer les dernières dépendances de compatibilité au niveau
du graphe applicatif, puis ajouter une abstraction générique de credentials liés (aujourd'hui
ZCode/Cursor) avec parent account id, namespace stable, ownership check et suppression groupée.


### Fondation de l'identité générique des credentials liés

- HEAD de départ vérifié : `94cc367ff854e2dcc294f93da8f4fcc7b2b07e96`, branche exclusive `feature/consumer-ai-subscription-monitoring`.
- Ajout de `LinkedCredentialNamespace` dans `core:auth` : namespace applicatif stable,
  identifiant canonique à longueur délimitée (sans collision liée aux séparateurs) et alias
  historique facultatif pour préparer la migration des identifiants existants.
- Le namespace ne dépend ni du nom affiché ni d'une classe de provider. Sa représentation
  textuelle n'expose aucun secret.
- Tests communs ajoutés pour l'isolation des namespaces, les identifiants parent ambigus,
  les alias historiques et le rejet des identifiants instables.
- Cette tranche pose le contrat d'identité ; le raccordement au stockage et le remplacement
  effectif des chemins ZCode/Cursor dans `SignInManager` restent à faire. Ne pas considérer
  les credentials liés comme migrés ou entièrement génériques à ce stade.

**Prochaine tâche concrète :** intégrer `LinkedCredentialNamespace` à `SignInManager` et au
runtime : lecture canonique avec fallback legacy, validation du parent/provider, persistance CAS,
suppression ciblée et suppression groupée avec le compte parent.


### Raccordement générique des credentials liés à SignInManager

- Ajout de `signInToLinkedCredential(accountId, namespaceId, tokens)` avec résolution
  dans les namespaces enregistrés, validation du provider parent, détection des doublons
  inter-comptes, persistance canonique avec CAS et rafraîchissement du parent.
- Les méthodes ZCode/Cursor sont conservées comme wrappers de compatibilité.
- Migration opportuniste : lecture de l'identifiant historique si la clé canonique est absente,
  écriture canonique avant suppression de l'ancienne clé. La déconnexion supprime les clés
  canoniques et historiques de chaque namespace enregistré.
- Tests ajoutés pour migration et refus des namespaces inconnus. Tests non exécutés.
- Limite : la restauration, validation et actualisation indépendantes des credentials liés
  ne sont pas encore exposées par le runtime.

**Prochaine tâche :** API runtime générique de cycle de vie des credentials liés, puis
suppression indépendante et couverture des conflits de révision.


### Cycle de vie runtime des credentials liés

- `ProviderAuthConnector` expose désormais `restoreLinked`, `validateLinked` et
  `removeLinked`, avec résolution canonical puis fallback legacy et validation stricte du provider.
- `ProviderRuntimeConnector` relaie ces capacités sans coupler le runtime à un namespace particulier.
- La suppression indépendante ne touche ni le credential parent ni les credentials liés d'autres
  comptes ; les alias historiques sont également supprimés.
- Test ajouté couvrant restauration, validation, suppression indépendante et isolation d'un compte
  frère. Tests non exécutés.
- Limite : la migration legacy vers canonical est déclenchée par le prochain sign-in générique ;
  une lecture/restauration seule n'effectue pas encore de réécriture opportuniste.

**Prochaine tâche :** raccorder les consommateurs de ZCode/Cursor au runtime générique
(`restoreLinked`/`validateLinked`), puis rendre les politiques de suppression parent/enfant
explicites et couvrir les conflits CAS et les erreurs de stockage.


### Raccordement des lectures de credentials liés au runtime

- `AccountQuotaFetcher` reçoit désormais le `ProviderRuntimeRegistry` depuis `DataGraph`.
- Les lectures/refresh des credentials secondaires ZCode et Cursor passent par `validateLinked(parentAccountId, namespace)` au lieu de demander directement un credential à `CredentialProvider` avec un identifiant spécifique.
- Les identifiants historiques restent utilisables via le fallback du namespace ; les chemins de quota gardent leurs comportements tolérants aux erreurs et leurs délais de sync.
- `ProviderAuthConnector.restoreLinked` vérifie maintenant que l'identifiant stocké correspond exactement à la clé canonique ou legacy dérivée du parent. Un credential déposé sous la clé d'un parent mais déclarant un autre propriétaire est rejeté avant validation/refresh.
- Test ajouté : rejet d'un credential lié dont le champ propriétaire désigne un autre parent.
- Fichiers modifiés : `ProviderAuthConnector.kt`, `AccountQuotaFetcher.kt`, `DataGraph.kt`, `ProviderAuthConnectorTest.kt`.
- Commits : `b7777a2b`, `13742696`, `c8d2b83a`, `92d0e8e1`.
- Tests non exécutés pendant cette tranche.

**Prochaine tâche :** raccorder les consommateurs de connexion ZCode/Cursor à `signInToLinkedCredential` (les wrappers ne doivent subsister que pour compatibilité), puis compléter le nettoyage idempotent parent/enfant et les tests CAS/migration.


### Suppression parent/enfant via le cycle de vie des credentials liés

- La suppression d'un credential lié vérifie désormais que son `accountId` correspond exactement à l'identifiant canonique ou legacy calculé depuis le parent demandé. Un credential placé sous la clé d'un parent mais déclarant un autre parent est refusé et conservé.
- `SignInManager.signOut` délègue maintenant la suppression des enfants à `removeLinked(parent, namespace)` du connecteur runtime (ou auth en compatibilité), au lieu de supprimer leurs clés comme de simples comptes indépendants.
- La suppression parent/enfant reste sérialisée avec les sign-ins secondaires par le verrou existant, ce qui empêche un sign-in en cours de recréer un enfant après le sign-out.
- Test ajouté : refus de supprimer un credential forgé qui revendique un autre parent, avec vérification que le secret reste intact.
- Fichiers : `ProviderAuthConnector.kt`, `SignInManager.kt`, `ProviderAuthConnectorTest.kt`.
- Commits : `72cbbb23`, `df1057c3`, `8fd8fed7`, `25e98d42`.
- Tests/build/CI non exécutés pendant cette tranche.

**Prochaine tâche :** compléter la migration legacy en lecture/restauration sans sign-in interactif, puis ajouter les états de compte actif/inactif et les règles de sélection déterministe au niveau repository/runtime.


### Migration opportuniste des credentials liés à la restauration

- `restoreLinked` tente désormais d'abord l'identifiant canonique. Si seul l'ancien identifiant existe, il valide son provider et son ownership, puis migre le credential vers la clé canonique sans demander de nouveau sign-in.
- La migration utilise un CAS avec révision attendue nulle. En cas de course avec une nouvelle connexion, seul le gagnant retire l'ancienne clé ; le perdant relit la valeur canonique gagnante et ne supprime jamais le credential legacy concurrent.
- La suppression legacy n'intervient qu'après une écriture canonique réussie. Les données de credential et leur identité provider sont préservées.
- Tests ajoutés : migration legacy lors d'une restauration et refus de suppression d'un credential qui revendique un autre parent.
- Fichiers : `ProviderAuthConnector.kt`, `ProviderAuthConnectorTest.kt`.
- Commits : `dfadadf1`, `956b4c62`.
- Tests/build/CI non exécutés.

**Prochaine tâche :** couvrir explicitement les courses de migration et de sign-in, puis intégrer le statut actif/inactif des comptes dans le repository et dans la sélection des comptes à synchroniser.


- Couverture supplémentaire : test du sign-out avec registre auth/runtime injecté, vérifiant la suppression via namespace du credential canonique et de l'alias historique. Commit : `90ed02cf`.
