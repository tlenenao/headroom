package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthException
import dev.sebastiano.headroom.auth.CredentialProvider
import dev.sebastiano.headroom.auth.CursorCredential
import dev.sebastiano.headroom.auth.StoredCredential
import dev.sebastiano.headroom.auth.ZCodeCredential
import dev.sebastiano.headroom.auth.ZCodeTokens
import dev.sebastiano.headroom.model.Account
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.quota.CursorSignIn
import dev.sebastiano.headroom.quota.ProviderConnectorRegistry
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.ProviderQuotaFetcherRegistry
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import dev.sebastiano.headroom.quota.QuotaFetchers
import dev.sebastiano.headroom.quota.ResetClients
import dev.sebastiano.headroom.quota.ResetRead
import dev.sebastiano.headroom.quota.ZCodeSignIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException

/**
 * Fetches one account's quota with a credential that is valid now, refreshing it if needed. For
 * providers with resets, it reads them in parallel with the usage and adds them to the snapshot. A
 * reset read that fails never fails the fetch: the snapshot says so, and the app keeps the resets
 * it read last.
 *
 * A Z.AI account's resets need its ZCode sign-in, which is saved next to its API key under
 * [ZCodeCredential.idFor] its id. The reset read's credentials carry it as
 * [ProviderCredentials.zCode], refreshed when needed, while the usage fetch runs with the API key
 * alone. A ZCode sign-in that does not work never fails the usage fetch, and a sync waits for it at
 * most [SECOND_SIGN_IN_WAIT].
 *
 * A Grok account's Cursor windows need its Cursor sign-in, saved next to its xAI sign-in under
 * [CursorCredential.idFor] its id. The usage fetch's credentials carry it as
 * [ProviderCredentials.cursor], refreshed when needed. A Cursor sign-in that does not work never
 * fails the Grok fetch, and a sync waits for it at most [SECOND_SIGN_IN_WAIT]. The reset path does
 * not carry it: a redeem uses the xAI token alone, and must not wait on Cursor.
 */
public class AccountQuotaFetcher(
    private val credentials: CredentialProvider,
    private val connectors: ProviderConnectorRegistry,
    private val resets: ResetClients = ResetClients.None,
    private val runtime: ProviderRuntimeRegistry? = null,
    private val externalQuotaFetchers: ProviderQuotaFetcherRegistry =
        runtime?.externalQuotas ?: ProviderQuotaFetcherRegistry(),
    private val externalCredentialsResolver:
        dev.sebastiano.headroom.quota.ExternalProviderCredentialsResolver? =
        null,
) {
    /** Source-compatible adapter for callers that still construct the legacy fetcher collection. */
    public constructor(
        credentials: CredentialProvider,
        fetchers: QuotaFetchers,
        resets: ResetClients = ResetClients.None,
        runtime: ProviderRuntimeRegistry? = null,
    ) : this(credentials, fetchers.connectors, resets, runtime)

    public suspend fun fetch(account: Account): QuotaResult {
        // Once the unified runtime is supplied it is authoritative: a quota-only registration
        // must not be used when the matching auth connector is absent (or vice versa).
        val fetcher =
            if (runtime != null) {
                runtime.getById(account.provider.id)?.quotaFetcher
            } else {
                connectors.getOrNull(account.provider)?.quotaFetcher
            }
                ?: return QuotaResult.Failure(
                    QuotaErrorKind.Unknown,
                    "No complete provider runtime for ${account.provider.id}",
                )
        val credential =
            try {
                validCredential(account)
            } catch (failure: AuthException) {
                return QuotaResult.Failure(failure.toErrorKind(), failure.message.orEmpty())
            } catch (failure: IOException) {
                // The token store could not read or write the credential.
                return QuotaResult.Failure(QuotaErrorKind.Unknown, failure.message.orEmpty())
            }
        val reader = resets.reader(account.provider)
        return coroutineScope {
            // Only the reset read needs the ZCode sign-in. A sync waits for it only so long, so a
            // token endpoint that does not answer never holds up the usage.
            val resetRead = reader?.let {
                async {
                    it.read(
                        credential.toProviderCredentials(
                            zCode = syncZCodeSignIn(account),
                            cursor = null,
                        ),
                    )
                }
            }
            // Only the usage fetch needs the Cursor sign-in. A sync waits for it only so long, so
            // a token endpoint that does not answer never holds up the usage.
            val usageCredentials =
                credential.toProviderCredentials(
                    zCode = null,
                    cursor = syncCursorSignIn(account),
                )
            when (val result = fetcher.fetch(usageCredentials)) {
                is QuotaResult.Success -> {
                    val read = resetRead?.await()
                    QuotaResult.Success(
                        result.snapshot.copy(
                            accountId = account.id,
                            resets = (read as? ResetRead.Known)?.availability,
                            resetsReadFailed = read == ResetRead.Failed,
                        ),
                    )
                }
                is QuotaResult.Failure -> {
                    resetRead?.cancel()
                    result
                }
            }
        }
    }

    /**
     * Executes an open-ended provider fetch with credentials already validated by its auth
     * integration. Provider and account identities are checked at this boundary so a buggy
     * connector cannot return another account's quota or impersonate a different provider.
     *
     * This accepts [ProviderId] rather than [Account]: the persisted Account model is still
     * enum-backed. External account storage is being migrated separately. No credential is read,
     * refreshed, or persisted by this method.
     */
    /**
     * Resolves and validates an external account's credentials through its auth integration, then
     * executes its registered quota fetcher. This is the normal end-to-end entry point for
     * dynamically installed providers; callers do not need to pass raw credentials around.
     */
    public suspend fun fetchExternal(
        providerId: ProviderId,
        accountId: String,
    ): ProviderQuotaResult {
        require(accountId.isNotBlank()) { "An external quota fetch needs an account id" }
        val resolver =
            externalCredentialsResolver
                ?: return ProviderQuotaResult.Failure(
                    QuotaErrorKind.Auth,
                    "No external credential resolver is configured for " + providerId,
                )
        val resolved =
            try {
                resolver.resolve(providerId, accountId)
            } catch (failure: AuthException) {
                return ProviderQuotaResult.Failure(failure.toErrorKind(), failure.message.orEmpty())
            } catch (failure: IOException) {
                return ProviderQuotaResult.Failure(
                    QuotaErrorKind.Unknown,
                    failure.message.orEmpty(),
                )
            }
                ?: return ProviderQuotaResult.Failure(
                    QuotaErrorKind.Auth,
                    "No usable credentials for external account " + accountId,
                )
        return fetchExternal(providerId, accountId, resolved)
    }

    public suspend fun fetchExternal(
        providerId: ProviderId,
        accountId: String,
        credentials: ProviderCredentials,
    ): ProviderQuotaResult {
        require(accountId.isNotBlank()) { "An external quota fetch needs an account id" }
        val fetcher =
            externalQuotaFetchers.get(providerId)
                ?: return ProviderQuotaResult.Failure(
                    QuotaErrorKind.Unknown,
                    "No external quota fetcher registered for " + providerId,
                )
        return when (val result = fetcher.fetch(credentials)) {
            is ProviderQuotaResult.Failure -> result
            is ProviderQuotaResult.Success -> {
                val snapshot = result.snapshot
                when {
                    snapshot.providerId != providerId ->
                        ProviderQuotaResult.Failure(
                            QuotaErrorKind.Unknown,
                            "External quota fetcher returned provider " +
                                snapshot.providerId +
                                " for " +
                                providerId,
                        )
                    snapshot.accountId != accountId ->
                        ProviderQuotaResult.Failure(
                            QuotaErrorKind.Unknown,
                            "External quota fetcher returned a snapshot for a different account",
                        )
                    else -> result
                }
            }
        }
    }

    /**
     * The credential of [account] as the reset redeemers need it, refreshed when needed. A reset
     * only ever uses a provider's own token, so this does not resolve a second sign-in's: waiting
     * on one that does not answer would hold up a redeem, which the user is racing a clock to make.
     * The usage fetch asks for the Cursor sign-in on its own, where it is the point.
     *
     * @throws AuthException when there is no working sign-in.
     * @throws IOException when the token store cannot be read or written.
     */
    internal suspend fun providerCredentials(account: Account): ProviderCredentials =
        validCredential(account).toProviderCredentials(zCode = zCodeSignIn(account), cursor = null)

    /** [zCodeSignIn] for a sync: unavailable when it takes longer than [SECOND_SIGN_IN_WAIT]. */
    private suspend fun syncZCodeSignIn(account: Account): ZCodeSignIn? {
        if (account.provider != Provider.ZAi) return null
        return withTimeoutOrNull(SECOND_SIGN_IN_WAIT.inWholeMilliseconds) { zCodeSignIn(account) }
            ?: ZCodeSignIn.Unavailable
    }

    /** [cursorSignIn] for a sync: unavailable when it takes longer than [SECOND_SIGN_IN_WAIT]. */
    private suspend fun syncCursorSignIn(account: Account): CursorSignIn? {
        if (account.provider != Provider.Grok) return null
        return withTimeoutOrNull(SECOND_SIGN_IN_WAIT.inWholeMilliseconds) { cursorSignIn(account) }
            ?: CursorSignIn.Unavailable
    }

    /** The Cursor sign-in of a Grok account, refreshed when needed. Null for other providers. */
    private suspend fun cursorSignIn(account: Account): CursorSignIn? {
        if (account.provider != Provider.Grok) return null
        return try {
            val credential =
                if (runtime != null) {
                    runtime
                        .getById(account.provider.id)
                        ?.validateLinked(account.id, CursorCredential.namespace)
                        ?: throw AuthException.SignInFailed(
                            "No complete provider runtime for ${account.provider.id}",
                        )
                } else {
                    credentials.validCredential(
                        CursorCredential.idFor(account.id),
                        account.provider,
                    )
                }
            CursorSignIn.Ready(credential.accessToken)
        } catch (failure: AuthException) {
            when (failure) {
                is AuthException.NotSignedIn,
                is AuthException.SignInExpired,
                is AuthException.SignInFailed -> CursorSignIn.Missing
                is AuthException.Rejected ->
                    if (failure.requiresSignIn) CursorSignIn.Missing else CursorSignIn.Unavailable
                is AuthException.Network,
                is AuthException.TimedOut,
                is AuthException.InvalidResponse -> CursorSignIn.Unavailable
            }
        } catch (_: IOException) {
            CursorSignIn.Unavailable
        }
    }

    /** The ZCode sign-in of a Z.AI account, refreshed when needed. Null for other providers. */
    private suspend fun zCodeSignIn(account: Account): ZCodeSignIn? {
        if (account.provider != Provider.ZAi) return null
        return try {
            val credential =
                if (runtime != null) {
                    runtime
                        .getById(account.provider.id)
                        ?.validateLinked(account.id, ZCodeCredential.namespace)
                        ?: throw AuthException.SignInFailed(
                            "No complete provider runtime for ${account.provider.id}",
                        )
                } else {
                    credentials.validCredential(
                        ZCodeCredential.idFor(account.id),
                        account.provider,
                    )
                }
            val tokens = credential.refreshToken?.let(ZCodeTokens::decode)
            if (tokens == null) ZCodeSignIn.Missing
            else ZCodeSignIn.Ready(tokens.zCodeJwt, credential.accessToken)
        } catch (failure: AuthException) {
            when (failure) {
                is AuthException.NotSignedIn,
                is AuthException.SignInExpired,
                is AuthException.SignInFailed -> ZCodeSignIn.Missing
                is AuthException.Rejected ->
                    if (failure.requiresSignIn) ZCodeSignIn.Missing else ZCodeSignIn.Unavailable
                is AuthException.Network,
                is AuthException.TimedOut,
                is AuthException.InvalidResponse -> ZCodeSignIn.Unavailable
            }
        } catch (_: IOException) {
            ZCodeSignIn.Unavailable
        }
    }

    private suspend fun validCredential(account: Account): StoredCredential =
        if (runtime != null) {
            runtime.getById(account.provider.id)?.validate(account.id)
                ?: throw AuthException.SignInFailed(
                    "No complete provider runtime for ${account.provider.id}",
                )
        } else {
            credentials.validCredential(account.id, account.provider)
        }

    private fun StoredCredential.toProviderCredentials(
        zCode: ZCodeSignIn?,
        cursor: CursorSignIn?,
    ) =
        ProviderCredentials(
            // Copilot's usage endpoint takes the long-lived GitHub token, not the Copilot token.
            accessToken =
                if (provider == Provider.Copilot) gitHubToken ?: accessToken else accessToken,
            // Codex sends the ChatGPT account id as a header.
            accountId = if (provider == Provider.Codex) chatGptAccountId else providerAccountId,
            // JetBrains trades the ID token for a JetBrains AI token to read the quota.
            idToken = if (provider == Provider.JetBrains) jetBrainsIdToken else null,
            // JetBrains switches the refresh token's audience to list the account's AI licenses.
            refreshToken = if (provider == Provider.JetBrains) refreshToken else null,
            zCode = zCode,
            cursor = cursor,
        )

    private fun AuthException.toErrorKind(): QuotaErrorKind =
        when (this) {
            is AuthException.Network,
            is AuthException.TimedOut -> QuotaErrorKind.Network
            is AuthException.Rejected ->
                if (requiresSignIn) QuotaErrorKind.Auth else QuotaErrorKind.Unknown
            is AuthException.NotSignedIn,
            is AuthException.SignInExpired,
            is AuthException.SignInFailed -> QuotaErrorKind.Auth
            is AuthException.InvalidResponse -> QuotaErrorKind.Parse
        }

    public companion object {
        /**
         * How long a sync waits for a second sign-in (ZCode, Cursor), refresh included. A token
         * endpoint that answers does so well within it. Past it, the sync goes on without the
         * windows or resets that sign-in would have read.
         */
        public val SECOND_SIGN_IN_WAIT: Duration = 5.seconds

        /** The former name of [SECOND_SIGN_IN_WAIT], kept for source compatibility. */
        public val ZCODE_SIGN_IN_WAIT: Duration = SECOND_SIGN_IN_WAIT
    }
}
