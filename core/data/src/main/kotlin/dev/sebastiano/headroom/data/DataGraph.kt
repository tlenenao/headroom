package dev.sebastiano.headroom.data

import android.content.Context
import android.util.Log
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import dev.sebastiano.headroom.auth.AuthMethods
import dev.sebastiano.headroom.auth.ExternalCredentialProvider
import dev.sebastiano.headroom.auth.ExternalCredentialRefresher
import dev.sebastiano.headroom.auth.ExternalCredentialStore
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnector
import dev.sebastiano.headroom.auth.ExternalProviderAuthenticator
import dev.sebastiano.headroom.auth.KtorAuthHttpClient
import dev.sebastiano.headroom.auth.McpOAuthTokenRefresher
import dev.sebastiano.headroom.auth.ProviderAuthConnector
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.TokenStore
import dev.sebastiano.headroom.data.account.AccountQuotaFetcher
import dev.sebastiano.headroom.data.account.AndroidSignInNotifier
import dev.sebastiano.headroom.data.account.EncryptedExternalCredentialStore
import dev.sebastiano.headroom.data.account.EncryptedTokenStore
import dev.sebastiano.headroom.data.account.ExternalAccountManager
import dev.sebastiano.headroom.data.account.ProviderRuntimeRegistry
import dev.sebastiano.headroom.data.account.RestoreCredentials
import dev.sebastiano.headroom.data.account.SharedPreferencesSignInAlertLedger
import dev.sebastiano.headroom.data.account.SignInAlertingRepository
import dev.sebastiano.headroom.data.account.SignInAlerts
import dev.sebastiano.headroom.data.account.SignInManager
import dev.sebastiano.headroom.data.account.SignInNotifier
import dev.sebastiano.headroom.data.account.SyncedResetProvider
import dev.sebastiano.headroom.data.account.TinkCredentialCipher
import dev.sebastiano.headroom.data.hub.AppHub
import dev.sebastiano.headroom.data.reset.AlarmResetScheduler
import dev.sebastiano.headroom.data.reset.AndroidResetLog
import dev.sebastiano.headroom.data.reset.AndroidResetNotifier
import dev.sebastiano.headroom.data.reset.AndroidResetReminderNotifier
import dev.sebastiano.headroom.data.reset.ResetAlarm
import dev.sebastiano.headroom.data.reset.ResetAlarmPlanner
import dev.sebastiano.headroom.data.reset.ResetCheckWorker
import dev.sebastiano.headroom.data.reset.ResetChecker
import dev.sebastiano.headroom.data.reset.ResetIsland
import dev.sebastiano.headroom.data.reset.ResetReminderAlarm
import dev.sebastiano.headroom.data.reset.ResetReminders
import dev.sebastiano.headroom.data.reset.SharedPreferencesResetAttemptStore
import dev.sebastiano.headroom.data.reset.SharedPreferencesResetLedger
import dev.sebastiano.headroom.data.reset.SharedPreferencesResetReminderLedger
import dev.sebastiano.headroom.data.sync.HeadroomWorkerFactory
import dev.sebastiano.headroom.data.sync.SyncWorker
import dev.sebastiano.headroom.hub.accounts.GatedAccounts
import dev.sebastiano.headroom.hub.accounts.GatedResets
import dev.sebastiano.headroom.hub.accounts.HubMoves
import dev.sebastiano.headroom.hub.accounts.HubOrOwnAccounts
import dev.sebastiano.headroom.hub.accounts.HubOrOwnEvents
import dev.sebastiano.headroom.hub.accounts.HubOrOwnResets
import dev.sebastiano.headroom.hub.accounts.HubOrOwnSettings
import dev.sebastiano.headroom.hub.accounts.MoverParts
import dev.sebastiano.headroom.hub.accounts.StoredRecords
import dev.sebastiano.headroom.hub.client.HubConnector
import dev.sebastiano.headroom.hub.client.NetworkHubConnector
import dev.sebastiano.headroom.model.AlertPreferences
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.PromptDismissals
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.ResetAttempts
import dev.sebastiano.headroom.model.ResetEventLog
import dev.sebastiano.headroom.model.ResetProvider
import dev.sebastiano.headroom.model.SettingsRepository
import dev.sebastiano.headroom.model.UsagePoint
import dev.sebastiano.headroom.quota.KtorQuotaHttpClient
import dev.sebastiano.headroom.quota.PerplexityComputerQuotaFetcher
import dev.sebastiano.headroom.quota.ProviderQuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers
import dev.sebastiano.headroom.quota.ResetClients
import dev.sebastiano.headroom.quota.ResetLog
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/** Implemented by the Application, so receivers and workers can reach the [DataGraph]. */
public interface DataGraphOwner {
    public val dataGraph: DataGraph
}

/**
 * Builds and owns the data layer: Room, DataStore, the repository, the settings, reset alarms and
 * background work. The app creates one per process and passes in how to fetch an account's quota.
 */
// The composition root: its functions hand the app one way into what it wires.
@Suppress("TooManyFunctions")
public class DataGraph(
    context: Context,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Clock.System::now,
    credentialCipher: TinkCredentialCipher = TinkCredentialCipher(context),
    /** Where sign-in tokens live. Defaults to the encrypted on-device store. */
    public val tokenStore: TokenStore = EncryptedTokenStore(context, credentialCipher),
    /** Creates, retrieves and clears Android's Restore Credentials key for device migration. */
    public val restoreCredentials: RestoreCredentials =
        RestoreCredentials(context, credentialCipher),
    /** How each provider signs in and refreshes its tokens. */
    public val authMethods: AuthMethods = AuthMethods(),
    quotaFetchers: QuotaFetchers =
        QuotaFetchers.create(jetBrainsLog = { Log.i(JETBRAINS_LOG_TAG, it) }),
    /** Shows a reset on the screen, when the app allows it. The default never shows. */
    resetIsland: ResetIsland = ResetIsland.None,
    /** Where the reset clients write what they ask and get: logcat, under `HeadroomResets`. */
    resetLog: ResetLog = AndroidResetLog,
    /** Reads and uses the usage-limit resets of the providers that have them. */
    resetClients: ResetClients = ResetClients.create(log = resetLog),
    /** Whether the user can see the app. It is connected to its hub only then. */
    isVisible: StateFlow<Boolean> = MutableStateFlow(false),
    hubConnector: HubConnector = NetworkHubConnector(),
    /** The one thread that talks to the hub. */
    hubContext: CoroutineContext = Dispatchers.Main.immediate,
    /** Accounts have got new IDs, from the old one to that of the hub. See [HubMoves]. */
    private val onNewAccountIds: suspend (Map<String, String>) -> Unit = {},
    /** Encrypted credential storage shared by dynamically installed provider connectors. */
    public val externalCredentialStore: ExternalCredentialStore =
        EncryptedExternalCredentialStore(context, credentialCipher),
) {
    private val appContext = context.applicationContext

    /** One shared per-account refresh coordinator for quota reads and auth connector operations. */
    public val credentialProvider = authMethods.credentialProvider(tokenStore)

    /** All real provider auth operations, backed by the same encrypted account store. */
    public val providerAuthConnectors: ProviderAuthConnectorRegistry =
        authMethods.connectorRegistry(tokenStore, credentialProvider)

    /**
     * The unified runtime registry: every advertised provider has both its real sign-in/session
     * connector and its real quota fetcher. Both operations still use their existing
     * implementations.
     */
    public val providerRuntime: ProviderRuntimeRegistry =
        ProviderRuntimeRegistry(
            providerAuthConnectors,
            quotaFetchers,
            externalAuthConnectors =
                dev.sebastiano.headroom.auth.ExternalProviderAuthConnectorRegistry(),
        )

    /**
     * Installs a provider runtime that is not currently registered.
     *
     * Registration fails if either authentication or quota is already installed. Use
     * [replaceProviderRuntime] when deliberately replacing an existing complete runtime. Persisted
     * credentials are retained and become usable again when the provider is installed.
     */
    public fun registerProviderRuntime(
        auth: ProviderAuthConnector,
        quotaFetcher: QuotaFetcher,
    ) {
        providerRuntime.register(auth, quotaFetcher)
    }

    /** Installs several new provider runtimes after validating the complete batch. */
    public fun registerProviderRuntimes(
        connectors: List<Pair<ProviderAuthConnector, QuotaFetcher>>,
    ) {
        providerRuntime.registerAll(connectors)
    }

    /** Reports installed authentication and quota capabilities for one provider id. */
    public fun providerRuntimeAvailability(
        providerId: String,
    ): dev.sebastiano.headroom.data.account.ProviderRuntimeAvailability =
        providerRuntime.availability(providerId)

    /** Returns a point-in-time availability snapshot for all known provider ids. */
    public fun providerRuntimeAvailability():
        List<dev.sebastiano.headroom.data.account.ProviderRuntimeAvailability> =
        providerRuntime.availability()

    /**
     * Replaces one provider's live auth and quota implementations.
     *
     * This is the supported entry point for installing or upgrading a provider implementation after
     * graph construction. Existing account credentials remain in [tokenStore] and are not copied,
     * migrated, or removed by a runtime replacement.
     */
    public fun replaceProviderRuntime(
        auth: ProviderAuthConnector,
        quotaFetcher: QuotaFetcher,
    ): dev.sebastiano.headroom.data.account.ProviderRuntimeConnector? =
        providerRuntime.replace(auth, quotaFetcher)

    /**
     * Replaces several provider implementations after validating the whole batch. The returned
     * previous runtimes follow the input order.
     */
    public fun replaceProviderRuntimes(
        connectors: List<Pair<ProviderAuthConnector, QuotaFetcher>>,
    ): List<dev.sebastiano.headroom.data.account.ProviderRuntimeConnector?> =
        providerRuntime.replaceAll(connectors)

    /** Describes one installed provider, including partial installations. */
    public fun providerRuntimeDescriptor(
        providerId: String,
    ): dev.sebastiano.headroom.data.account.ProviderRuntimeDescriptor? =
        providerRuntime.descriptor(providerId)

    /** Lists installed provider descriptors without exposing authentication or quota instances. */
    public fun providerRuntimeDescriptors():
        List<dev.sebastiano.headroom.data.account.ProviderRuntimeDescriptor> =
        providerRuntime.descriptors()

    /**
     * Removes one provider's runtime while retaining all persisted account credentials. A later
     * replacement can reactivate those credentials.
     */
    public fun removeProviderRuntime(
        providerId: String,
    ): dev.sebastiano.headroom.data.account.ProviderRuntimeConnector? =
        providerRuntime.unregister(providerId)

    /**
     * Removes several provider runtimes after validating the entire request. Results preserve the
     * requested order; absent providers are represented by null.
     */
    public fun removeProviderRuntimes(
        providerIds: List<String>,
    ): List<dev.sebastiano.headroom.data.account.ProviderRuntimeConnector?> =
        providerRuntime.unregisterAll(providerIds)

    private val storage = openHeadroomStorage(appContext, scope)

    /** One shared Room-backed external quota repository for management and UI observation. */
    private val externalQuotaRepository = storage.externalQuotas(scope)

    /** Manager for persisted accounts belonging to dynamically installed provider runtimes. */
    public val externalAccounts: ExternalAccountManager =
        ExternalAccountManager(
            accounts = storage.externalAccounts(scope),
            runtimes = providerRuntime,
            quotas = externalQuotaRepository,
            credentials = externalCredentialStore,
        )

    /**
     * Live external account catalogue with its latest quota snapshot, refresh state and last error.
     * It remains separate from the enum-backed built-in quota repository.
     */
    public val externalAccountStates: StateFlow<List<ExternalAccountState>> =
        combine(externalQuotaRepository.accounts, externalAccounts.refreshingAccountIds) {
                accounts,
                refreshing ->
                accounts.map { account ->
                    account.copy(isRefreshing = account.account.id in refreshing)
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Persisted usage samples for one dynamically registered provider quota window. */
    public fun externalQuotaHistory(accountId: String, windowId: String): Flow<List<UsagePoint>> =
        externalQuotaRepository.history(accountId, windowId)

    /**
     * Creates an external auth connector backed by this graph's encrypted credential store.
     *
     * Provider modules should use this factory rather than constructing a connector with an
     * independent store: sign-in, refresh and account removal then share the same persisted
     * credential namespace owned by this application graph.
     */
    public fun createExternalProviderAuthConnector(
        providerId: ProviderId,
        authenticator: ExternalProviderAuthenticator,
        credentialProvider: ExternalCredentialProvider? = null,
        displayName: String = providerId.value,
    ): ExternalProviderAuthConnector =
        ExternalProviderAuthConnector(
            providerId = providerId,
            store = externalCredentialStore,
            authenticator = authenticator,
            credentialProvider = credentialProvider,
            displayName = displayName,
        )

    /**
     * Installs a complete open-ended provider runtime using the graph's encrypted credential store.
     */
    public fun registerExternalProviderRuntime(
        auth: ExternalProviderAuthConnector,
        quotaFetcher: ProviderQuotaFetcher,
    ) {
        require(auth.providerId.value.isNotBlank())
        providerRuntime.registerExternal(auth, quotaFetcher)
    }

    /**
     * Installs Perplexity Computer's OAuth-backed MCP quota connector.
     *
     * The platform supplies the interactive browser authenticator; this graph owns the encrypted
     * credential store, refresh coordinator and production quota transport. Repeated installation
     * is rejected by the runtime registry instead of silently replacing a live connector.
     */
    public fun installPerplexityComputerRuntime(
        authenticator: ExternalProviderAuthenticator,
    ): ExternalProviderAuthConnector {
        val providerId = ProviderId("perplexity-computer")
        val refresher: ExternalCredentialRefresher = McpOAuthTokenRefresher(KtorAuthHttpClient())
        val refreshCoordinator =
            ExternalCredentialProvider(
                store = externalCredentialStore,
                refreshers = mapOf(providerId to refresher),
                clock = Clock.System,
            )
        val auth =
            createExternalProviderAuthConnector(
                providerId = providerId,
                authenticator = authenticator,
                credentialProvider = refreshCoordinator,
                displayName = "Perplexity Computer",
            )
        registerExternalProviderRuntime(
            auth = auth,
            quotaFetcher = PerplexityComputerQuotaFetcher(KtorQuotaHttpClient()),
        )
        return auth
    }

    /** The user's hub. While there is one, it has the accounts, and the app's own ones wait. */
    public val hub: AppHub =
        AppHub(appContext, credentialCipher, hubConnector, isVisible, scope + hubContext)

    private val accountFetcher =
        AccountQuotaFetcher(
            credentialProvider,
            providerRuntime.quotas,
            resetClients,
            providerRuntime,
        )

    /** The user's app settings: used or left, and how often to sync in the background. */
    public val settings: SettingsRepository = HubOrOwnSettings(storage.settings, hub.link.live)

    /** The prompts the user dismissed, one per account. */
    public val promptDismissals: PromptDismissals = storage.promptDismissals

    private val roomRepository =
        storage.accounts(accountFetcher::fetch, clock, scope) {
            storage.settings.settings.first().historyRetention
        }

    /** Shows and removes the warning that an account's sign-in expired. */
    public val signInNotifier: SignInNotifier = AndroidSignInNotifier(appContext)

    private val signInAlerts =
        SignInAlerts(signInNotifier, SharedPreferencesSignInAlertLedger(appContext))

    /** The accounts of the hub, or the app's own ones. */
    public val repository: AccountsRepository =
        SignInAlertingRepository(
            HubOrOwnAccounts(
                GatedAccounts(roomRepository, hub.moves),
                hub.accounts,
                hub.scope,
                hub.moves,
            ),
            signInAlerts,
        )

    private val attemptStore = SharedPreferencesResetAttemptStore(appContext)
    private val attempts = ResetAttempts(clock, attemptStore)

    /**
     * The resets of the signed-in accounts: read by each sync and stored with the snapshot, and
     * used through the providers' reset clients, or through the hub.
     */
    public val resetProvider: ResetProvider =
        HubOrOwnResets(
            GatedResets(
                SyncedResetProvider(
                    // What storage holds now: right after a refresh, accounts.value may still be
                    // the old one.
                    accounts = { roomRepository.current() },
                    fetcher = accountFetcher,
                    clients = resetClients,
                    attempts = attempts,
                    clock = clock,
                    log = resetLog,
                ),
                hub.moves,
            ),
            hub.accounts,
        )

    /**
     * The resets used and expired, kept in Room for a year: each sync records the ones it finds
     * gone, and a redeem that works in Headroom is recorded here.
     */
    public val resetEvents: ResetEventLog = HubOrOwnEvents(storage.resetEvents(clock), hub.accounts)

    public val alertPreferences: AlertPreferences = storage.alertPreferences

    /** Turns finished sign-ins into accounts of the app's own, and signs these out. */
    private val signInManager: SignInManager =
        SignInManager(
            store = tokenStore,
            accounts = SignInAlertingRepository(roomRepository, signInAlerts),
            fetchers = quotaFetchers,
            runtimeConnectors = providerRuntime,
            onSignedIn = restoreCredentials::createRestoreCredential,
            onAllSignedOut = restoreCredentials::clearRestoreCredential,
        )

    /**
     * Saves a finished sign-in as an account of the app's own. One that was started before a move
     * must not add or change an account during it.
     *
     * @throws IOException while the accounts are on their way to a hub.
     */
    public suspend fun <T> saveSignIn(save: suspend SignInManager.() -> T): T =
        hub.moves.gate.pass({ throw IOException("The accounts are on their way to a hub") }) {
            signInManager.save()
        }

    /** Gives the accounts of this app to the hub. Use it on the main thread. */
    public val accountMoves: HubMoves by lazy {
        HubMoves(
            hub.moves,
            MoverParts(
                accounts = roomRepository,
                records = StoredRecords(tokenStore, storage, attempts, attemptStore::checkReadable),
                alerts = alertPreferences,
                clock = clock,
                onNewIds = onNewAccountIds,
                signOut = signInManager::signOut,
            ),
            hub.link.live,
            hub.scope,
        )
    }

    private val scheduler =
        AlarmResetScheduler(appContext) { overdue ->
            // Keep a check that is already running; only start one when none is queued.
            ResetCheckWorker.enqueue(
                appContext,
                overdue,
                attempt = 1,
                delay = null,
                policy = ExistingWorkPolicy.KEEP,
            )
        }

    private val resetReminders =
        ResetReminders(
            repository = repository,
            settings = { settings.settings.first() },
            ledger = SharedPreferencesResetReminderLedger(appContext),
            notifier = AndroidResetReminderNotifier(appContext),
            schedule = ResetReminderAlarm(appContext)::schedule,
            clock = clock,
        )

    public val workerFactory: WorkerFactory =
        HeadroomWorkerFactory(
            resetChecker =
                ResetChecker(
                    repository = repository,
                    notifier = AndroidResetNotifier(appContext, island = resetIsland),
                    ledger = SharedPreferencesResetLedger(appContext),
                    isEnabled = { accountId, window ->
                        alertPreferences.isEnabled(accountId, window).first()
                    },
                ),
            repository = repository,
            resetReminders = resetReminders,
            refreshExternalAccounts = { externalAccounts.refreshEnabledAccounts() },
        )

    /**
     * Keeps the periodic sync on the period from the settings, and reset alarms in step with
     * accounts and alert switches. Reset alarms do not depend on the sync period. The reset
     * reminder's alarm follows the resets the accounts hold and the settings.
     */
    @OptIn(FlowPreview::class)
    public fun start() {
        // A move that the last run of the app did not end goes on by itself.
        hub.scope.launch { accountMoves }
        scope.launch { reconcileRestoreCredentials() }
        scope.launch {
            settings.settings
                .map { it.syncFrequency }
                .distinctUntilChanged()
                .collect { SyncWorker.schedule(appContext, it) }
        }
        scope.launch {
            combine(repository.accounts, externalAccountStates, storage.alertChanges) { _, _, _ ->
                    Unit
                }
                .debounce(RESCHEDULE_DEBOUNCE_MS)
                .collect { rescheduleResetAlarms() }
        }
        scope.launch {
            combine(repository.accounts, settings.settings) { _, _ -> Unit }
                .debounce(RESCHEDULE_DEBOUNCE_MS)
                .collect { resetReminders.reschedule() }
        }
    }

    /**
     * Tier 1 (background) restoration: called synchronously from `BackupAgent.onRestoreFinished`
     * after the system restores the app's files. Unlocks the backed-up credential keyset and
     * restores background sync, reset alarms and reset reminders before the user opens the app.
     */
    public suspend fun onRestoreFinished() {
        restoreCredentials.restore()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(
                appContext,
                Configuration.Builder().setWorkerFactory(workerFactory).build(),
            )
        }
        SyncWorker.schedule(appContext, settings.settings.first().syncFrequency)
        rescheduleResetAlarms()
        rescheduleResetReminders()
    }

    /** Signs an account out and forgets it. The hub does that for its own accounts. */
    public suspend fun removeAccount(accountId: String) {
        if (hub.accounts.isOn) repository.removeAccount(accountId)
        else signInManager.signOut(accountId)
    }

    /** Closes the underlying database when a temporary [DataGraph] finishes background work. */
    public fun close() {
        storage.close()
    }

    /**
     * Tier 2 (foreground) restoration and back-fill: unlocks a restored keyset if background
     * restoration did not finish during device setup (then refreshes the restored accounts), and
     * ensures a restore credential exists when the user is already signed in.
     */
    public suspend fun reconcileRestoreCredentials() {
        val restored = restoreCredentials.restore()
        if (restored) {
            repository.refresh()
            externalAccounts.refreshEnabledAccounts()
            rescheduleResetAlarms()
            rescheduleResetReminders()
        }
        if (roomRepository.current().isNotEmpty()) {
            restoreCredentials.createRestoreCredential()
        }
    }

    public suspend fun rescheduleResetAlarms() {
        val accounts = repository.current()
        val externalAccounts = externalAccountStates.value
        val enabled =
            accounts
                .flatMap { state ->
                    state.snapshot?.windows.orEmpty().map { state.account.id to it }
                }
                .associate { (accountId, window) ->
                    (accountId to window.id) to
                        alertPreferences.isEnabled(accountId, window).first()
                }
        val alarms =
            ResetAlarmPlanner.plan(accounts, clock()) { accountId, window ->
                enabled[accountId to window.id] == true
            }
        val externalEnabled =
            externalAccounts
                .flatMap { state ->
                    state.snapshot?.windows.orEmpty().map { state.account.id to it }
                }
                .associate { (accountId, window) ->
                    (accountId to window.id) to
                        alertPreferences.isEnabled(accountId, window).first()
                }
        val externalAlarms =
            ResetAlarmPlanner.planExternal(externalAccounts, clock()) { accountId, window ->
                externalEnabled[accountId to window.id] == true
            }
        scheduler.replaceAll(clock(), alarms + externalAlarms)
    }

    /** Plans the reminder that a reset expires soon again, for example after a reboot. */
    internal suspend fun rescheduleResetReminders() {
        resetReminders.reschedule()
    }

    internal fun markAlarmFired(alarm: ResetAlarm) {
        scheduler.markFired(alarm)
    }

    /** Runs work from broadcast receivers on the app's own scope and dispatcher. */
    internal fun launchInBackground(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    private companion object {
        const val RESCHEDULE_DEBOUNCE_MS = 500L

        /** `adb logcat -s HeadroomJetBrains` shows the JetBrains AI quota calls. */
        const val JETBRAINS_LOG_TAG = "HeadroomJetBrains"
    }
}
