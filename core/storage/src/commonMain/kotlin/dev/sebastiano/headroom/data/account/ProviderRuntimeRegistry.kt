package dev.sebastiano.headroom.data.account

import dev.sebastiano.headroom.auth.AuthException
import dev.sebastiano.headroom.auth.AuthMethod
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnector
import dev.sebastiano.headroom.auth.ExternalProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.ExternalStoredCredential
import dev.sebastiano.headroom.auth.LinkedCredentialNamespace
import dev.sebastiano.headroom.auth.ProviderAuthConnector
import dev.sebastiano.headroom.auth.ProviderAuthConnectorRegistry
import dev.sebastiano.headroom.auth.StoredCredential
import dev.sebastiano.headroom.auth.TokenSet
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.ProviderId
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.quota.ProviderAuthenticationMethod
import dev.sebastiano.headroom.quota.ProviderConnectorMetadata
import dev.sebastiano.headroom.quota.ProviderConnectorRegistry
import dev.sebastiano.headroom.quota.ProviderCredentials
import dev.sebastiano.headroom.quota.ProviderQuotaFetcher
import dev.sebastiano.headroom.quota.ProviderQuotaFetcherRegistry
import dev.sebastiano.headroom.quota.ProviderQuotaResult
import dev.sebastiano.headroom.quota.QuotaFetcher
import dev.sebastiano.headroom.quota.QuotaFetchers
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

/**
 * Complete operational connector for one provider. It joins the independently implemented
 * authentication/session lifecycle and quota reader without making either module depend on the
 * other. Account ids remain the isolation key for every credential operation.
 */
public class ProviderRuntimeConnector
internal constructor(
    public val auth: ProviderAuthConnector,
    public val quotaFetcher: QuotaFetcher,
) {
    public val provider: Provider = auth.provider

    /** Starts the provider's actual local or remote sign-in flow. */
    public fun beginSignIn(remote: Boolean = false): AuthMethod = auth.beginSignIn(remote)

    /**
     * Saves credentials under this account id, preserving the store's compare-and-swap revision.
     */
    public suspend fun persist(
        accountId: String,
        tokens: TokenSet,
        expectedRevision: Long?,
    ): StoredCredential? = auth.persist(accountId, tokens, expectedRevision)

    /** Restores exactly one account's credential without refreshing or touching another account. */
    public suspend fun restore(accountId: String): StoredCredential? = auth.restore(accountId)

    /** Returns a valid credential, refreshing only this account when necessary. */
    public suspend fun validate(accountId: String): StoredCredential = auth.validate(accountId)

    /** Explicitly refreshes this account's credential when expired. */
    public suspend fun refresh(accountId: String): StoredCredential = auth.refresh(accountId)

    /** Restores one linked credential, including fallback to its legacy storage identity. */
    public suspend fun restoreLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential? = auth.restoreLinked(parentAccountId, namespace)

    /** Validates/refreshes a linked credential independently of the parent credential. */
    public suspend fun validateLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): StoredCredential = auth.validateLinked(parentAccountId, namespace)

    /** Removes one linked credential without removing its parent or sibling credentials. */
    public suspend fun removeLinked(
        parentAccountId: String,
        namespace: LinkedCredentialNamespace,
    ): Unit = auth.removeLinked(parentAccountId, namespace)

    /** Removes only this account's local credential; provider-side revocation is not implied. */
    public suspend fun removeAccount(accountId: String): Unit = auth.removeAccount(accountId)

    public val metadata: ProviderConnectorMetadata = auth.toConnectorMetadata()

    init {
        require(quotaFetcher.provider == provider) {
            "Quota fetcher for ${quotaFetcher.provider.id} cannot serve ${provider.id}"
        }
    }
}

/** Complete runtime for an open-ended provider id, including authentication and quota execution. */
public class ExternalProviderRuntimeConnector
internal constructor(
    public val auth: ExternalProviderAuthConnector,
    public val quotaFetcher: ProviderQuotaFetcher,
) {
    public val providerId: ProviderId = auth.providerId

    public suspend fun signIn(accountId: String): ExternalStoredCredential = auth.signIn(accountId)

    public suspend fun restore(accountId: String): ExternalStoredCredential? =
        auth.restore(accountId)

    public suspend fun validate(accountId: String): ExternalStoredCredential =
        auth.validate(accountId)

    public suspend fun removeAccount(accountId: String): Boolean = auth.removeAccount(accountId)

    /** Validates/refreshes this account before invoking its provider-specific quota reader. */
    public suspend fun fetchQuota(accountId: String): ProviderQuotaResult {
        val credential =
            try {
                auth.validate(accountId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AuthException) {
                return ProviderQuotaResult.Failure(
                    kind = failure.toQuotaErrorKind(),
                    message = failure.message ?: "External provider authentication failed",
                )
            }
        val credentials =
            ProviderCredentials(
                accessToken = credential.accessToken,
                accountId = accountId,
                baseUrl = credential.baseUrl,
                idToken = credential.idToken,
                refreshToken = credential.refreshToken,
                providerAccountId = credential.providerAccountId,
            )
        val result =
            try {
                quotaFetcher.fetch(credentials)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AuthException) {
                return ProviderQuotaResult.Failure(
                    kind = failure.toUsageErrorKind(),
                    message = failure.message ?: "External provider quota authentication failed",
                )
            } catch (failure: IOException) {
                return ProviderQuotaResult.Failure(
                    kind = QuotaErrorKind.Network,
                    message = failure.message ?: "External provider quota request failed",
                )
            }
        if (result is ProviderQuotaResult.Success) {
            require(
                result.snapshot.providerId == providerId && result.snapshot.accountId == accountId,
            ) {
                "External quota fetcher returned a snapshot for a different provider account"
            }
        }
        return result
    }

    public val metadata: ProviderConnectorMetadata =
        ProviderConnectorMetadata(providerId.value, auth.displayName, emptySet())

    init {
        require(quotaFetcher.providerId == providerId) {
            "External quota fetcher for ${quotaFetcher.providerId} cannot serve $providerId"
        }
    }
}

/**
 * Point-in-time registration state for one provider runtime.
 *
 * This reports connector installation only; it deliberately does not imply that credentials are
 * valid, a provider is reachable, or a quota request would succeed.
 */
public data class ProviderRuntimeAvailability(
    public val providerId: String,
    public val hasAuthentication: Boolean,
    public val hasQuota: Boolean,
) {
    /** True only when both capabilities needed by account operations are installed. */
    public val isReady: Boolean
        get() = hasAuthentication && hasQuota
}

/**
 * Public, non-secret description of an installed provider runtime.
 *
 * The descriptor is assembled from the registered authentication connector and quota fetcher. It
 * describes implementation availability, not account sign-in state or provider reachability.
 */
public data class ProviderRuntimeDescriptor(
    public val metadata: ProviderConnectorMetadata,
    public val availability: ProviderRuntimeAvailability,
)

/**
 * Application-level connector registry. It composes the existing auth and quota registries into one
 * provider-indexed runtime surface while preserving their independent implementations.
 *
 * A runtime connector is published only when both real capabilities exist. This prevents a provider
 * from appearing operational merely because one half (sign-in or quota) was registered.
 */
// One facade over the auth and quota registries, with id overloads.
@Suppress("TooManyFunctions")
public class ProviderRuntimeRegistry(
    authConnectors: ProviderAuthConnectorRegistry,
    private val quotaFetchers: QuotaFetchers,
    externalQuotaFetchers: ProviderQuotaFetcherRegistry = ProviderQuotaFetcherRegistry(),
    externalAuthConnectors: ExternalProviderAuthConnectorRegistry =
        ExternalProviderAuthConnectorRegistry(),
) {
    /** The underlying auth registry, shared by sign-in and account session operations. */
    public val authentication: ProviderAuthConnectorRegistry = authConnectors

    /** The underlying quota registry, shared by account refresh operations. */
    public val quotas: ProviderConnectorRegistry = quotaFetchers.connectors

    /** Open-ended quota-only providers, kept separate from enum-backed legacy fetchers. */
    public val externalQuotas: ProviderQuotaFetcherRegistry = externalQuotaFetchers

    /** Open-ended provider authentication connectors, independent of the built-in enum. */
    public val externalAuthentication: ExternalProviderAuthConnectorRegistry =
        externalAuthConnectors

    /**
     * Returns a complete external runtime only when both authentication and quota are installed.
     */
    public fun getExternalRuntimeById(providerId: ProviderId): ExternalProviderRuntimeConnector? {
        val auth = externalAuthentication.get(providerId) ?: return null
        val quota = externalQuotas.get(providerId) ?: return null
        return ExternalProviderRuntimeConnector(auth, quota)
    }

    /** Installs authentication and quota for an open-ended provider id as one operation. */
    public fun registerExternal(
        auth: ExternalProviderAuthConnector,
        quotaFetcher: ProviderQuotaFetcher,
    ) {
        require(auth.providerId == quotaFetcher.providerId) {
            "External authentication and quota connectors must target the same provider"
        }
        require(externalAuthentication.get(auth.providerId) == null) {
            "External authentication is already registered for ${auth.providerId}"
        }
        require(externalQuotas.get(auth.providerId) == null) {
            "External quota is already registered for ${auth.providerId}"
        }
        externalQuotas.register(quotaFetcher)
        try {
            externalAuthentication.register(auth)
        } catch (
            // Undoes a half installation whatever failed, then rethrows.
            @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
            externalQuotas.unregister(auth.providerId)
            throw failure
        }
    }

    /** Resolves an external quota implementation by stable provider id. */
    public fun getExternalQuotaFetcher(providerId: ProviderId): ProviderQuotaFetcher? =
        externalQuotas.get(providerId)

    /**
     * Resolves the current registrations on every lookup. Auth and quota connectors may be
     * registered in either order during application startup; a runtime is exposed only after both
     * halves exist. Keeping references to the registries (rather than a startup snapshot) means
     * late provider installation is immediately visible to every consumer of this runtime.
     */
    public operator fun get(provider: Provider): ProviderRuntimeConnector {
        val auth = authentication.get(provider)
        val quota =
            quotas.getOrNull(provider)
                ?: throw NoSuchElementException("No quota connector for ${provider.id}")
        return ProviderRuntimeConnector(auth, quota.quotaFetcher)
    }

    public fun getById(id: String): ProviderRuntimeConnector? {
        val auth = authentication.getById(id) ?: return null
        val quota = quotas.getById(id) ?: return null
        return ProviderRuntimeConnector(auth, quota.quotaFetcher)
    }

    /** Typed lookup for callers that already hold a validated provider identity. */
    public fun getById(id: ProviderId): ProviderRuntimeConnector? {
        val auth = authentication.getById(id.value) ?: return null
        val quota = quotas.getById(id) ?: return null
        return ProviderRuntimeConnector(auth, quota.quotaFetcher)
    }

    /**
     * Reports the currently installed capabilities for an id, including unknown ids.
     *
     * The result is a point-in-time view over the underlying registries and is recalculated on
     * every call, so dynamic registration, replacement and removal are reflected immediately.
     */
    public fun availability(providerId: String): ProviderRuntimeAvailability =
        ProviderRuntimeAvailability(
            providerId = providerId,
            hasAuthentication =
                authentication.getById(providerId) != null ||
                    ProviderId.parseOrNull(providerId)?.let { externalAuthentication.get(it) } !=
                        null,
            hasQuota =
                quotas.getById(providerId) != null || externalQuotas.getById(providerId) != null,
        )

    /** Typed availability lookup; unknown but valid ids are reported as unavailable. */
    public fun availability(providerId: ProviderId): ProviderRuntimeAvailability =
        availability(providerId.value)

    /** Returns availability for every id present in either underlying registry. */
    public fun availability(): List<ProviderRuntimeAvailability> {
        val ids =
            (authentication.all().map { it.provider.id } +
                    externalAuthentication.all().map { it.providerId.value } +
                    quotas.all().map { it.metadata.id } +
                    externalQuotas.all().map { it.providerId.value })
                .distinct()
                .sorted()
        return ids.map(::availability)
    }

    /**
     * Installs both halves of a provider as one runtime operation. A failed authentication
     * registration rolls back the quota registration created by this call.
     */
    public fun register(auth: ProviderAuthConnector, quotaFetcher: QuotaFetcher) {
        registerAll(listOf(auth to quotaFetcher))
    }

    /**
     * Installs a complete set of provider runtimes after validating the entire batch.
     *
     * Validation is deliberately performed before either registry is mutated, so duplicate
     * providers, mismatched auth/quota pairs, and collisions with existing registrations cannot
     * leave a partially installed batch. If an unexpected registration failure occurs, only entries
     * installed by this invocation are rolled back.
     */
    public fun registerAll(connectors: List<Pair<ProviderAuthConnector, QuotaFetcher>>) {
        if (connectors.isEmpty()) return

        val ids = connectors.map { (auth, quota) ->
            require(auth.provider == quota.provider) {
                "Authentication and quota connectors must target the same provider"
            }
            auth.provider.id
        }
        require(ids.distinct().size == ids.size) {
            "A provider runtime may appear only once in a registration batch"
        }
        ids.forEach { id ->
            require(authentication.getById(id) == null) {
                "An authentication connector is already registered for $id"
            }
            require(quotas.getById(id) == null) {
                "A quota connector is already registered for $id"
            }
        }

        val installedQuotaIds = mutableListOf<String>()
        val installedAuthIds = mutableListOf<String>()
        try {
            connectors.forEach { (auth, quota) ->
                quotaFetchers.register(quota)
                installedQuotaIds += auth.provider.id
                authentication.register(auth)
                installedAuthIds += auth.provider.id
            }
        } catch (
            // Undoes a half installation whatever failed, then rethrows.
            @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
            installedAuthIds.asReversed().forEach(authentication::unregister)
            installedQuotaIds.asReversed().forEach(quotaFetchers::unregister)
            throw failure
        }
    }

    /**
     * Replaces a provider's operational connectors without touching its persisted credentials.
     *
     * A half-installed runtime is rejected rather than silently discarding an independently
     * registered capability. If installation fails, the previous complete runtime is restored. The
     * returned runtime is the one that was active before replacement, or null on first install.
     */
    public fun replace(
        auth: ProviderAuthConnector,
        quotaFetcher: QuotaFetcher,
    ): ProviderRuntimeConnector? {
        require(auth.provider == quotaFetcher.provider) {
            "Authentication and quota connectors must target the same provider"
        }
        val id = auth.provider.id
        val previousAuth = authentication.getById(id)
        val previousQuota = quotas.getById(id)?.quotaFetcher
        require((previousAuth == null) == (previousQuota == null)) {
            "Cannot replace incomplete provider runtime $id"
        }
        val previous =
            if (previousAuth != null && previousQuota != null) {
                ProviderRuntimeConnector(previousAuth, previousQuota)
            } else {
                null
            }

        if (previous != null) {
            authentication.unregister(id)
            quotaFetchers.unregister(id)
        }
        try {
            register(auth, quotaFetcher)
        } catch (
            // Undoes a half installation whatever failed, then rethrows.
            @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
            // register() rolls back its own partial installation. Restore the prior pair only
            // after confirming no replacement half remains.
            authentication.unregister(id)
            quotaFetchers.unregister(id)
            if (previous != null) {
                register(previous.auth, previous.quotaFetcher)
            }
            throw failure
        }
        return previous
    }

    /**
     * Replaces several provider runtimes as one validated lifecycle operation.
     *
     * Every requested pair is validated before existing registrations are touched. Existing
     * runtimes must be complete; partial registrations are rejected to avoid silently discarding a
     * capability installed by another subsystem. Persisted credentials are never modified.
     *
     * Returns the previous complete runtimes in the same order as [connectors], using null for
     * providers that were not previously registered.
     */
    public fun replaceAll(
        connectors: List<Pair<ProviderAuthConnector, QuotaFetcher>>,
    ): List<ProviderRuntimeConnector?> {
        if (connectors.isEmpty()) return emptyList()

        val ids = connectors.map { (auth, quota) ->
            require(auth.provider == quota.provider) {
                "Authentication and quota connectors must target the same provider"
            }
            auth.provider.id
        }
        require(ids.distinct().size == ids.size) {
            "A provider runtime may appear only once in a replacement batch"
        }

        val previous = connectors.map { (auth, _) ->
            val id = auth.provider.id
            val oldAuth = authentication.getById(id)
            val oldQuota = quotas.getById(id)?.quotaFetcher
            require((oldAuth == null) == (oldQuota == null)) {
                "Cannot replace incomplete provider runtime $id"
            }
            if (oldAuth != null && oldQuota != null) {
                ProviderRuntimeConnector(oldAuth, oldQuota)
            } else {
                null
            }
        }

        connectors.forEach { (auth, _) ->
            authentication.unregister(auth.provider.id)
            quotaFetchers.unregister(auth.provider.id)
        }
        try {
            registerAll(connectors)
        } catch (
            // Undoes a half installation whatever failed, then rethrows.
            @Suppress("TooGenericExceptionCaught") failure: Throwable,) {
            // Remove any replacement halves before restoring the previous complete set.
            connectors.forEach { (auth, _) ->
                authentication.unregister(auth.provider.id)
                quotaFetchers.unregister(auth.provider.id)
            }
            val restore = previous.filterNotNull().map { it.auth to it.quotaFetcher }
            if (restore.isNotEmpty()) registerAll(restore)
            throw failure
        }
        return previous
    }

    /**
     * Removes a set of provider runtimes after validating the complete request.
     *
     * Duplicate ids and half-installed runtimes are rejected before any registration is changed.
     * Results preserve the caller's order and contain null for providers that were not installed.
     * Persisted credentials are deliberately retained for later reinstallation.
     *
     * This synchronous operation does not lock the independently exposed registries. Callers must
     * serialize concurrent registry mutations.
     */
    public fun unregisterAll(providerIds: List<String>): List<ProviderRuntimeConnector?> {
        if (providerIds.isEmpty()) return emptyList()
        require(providerIds.distinct().size == providerIds.size) {
            "A provider runtime may appear only once in a removal batch"
        }

        val previous = providerIds.map { id ->
            val oldAuth = authentication.getById(id)
            val oldQuota = quotas.getById(id)?.quotaFetcher
            require((oldAuth == null) == (oldQuota == null)) {
                "Cannot remove incomplete provider runtime $id"
            }
            if (oldAuth != null && oldQuota != null) {
                ProviderRuntimeConnector(oldAuth, oldQuota)
            } else {
                null
            }
        }

        providerIds.forEach { id ->
            authentication.unregister(id)
            quotaFetchers.unregister(id)
            ProviderId.parseOrNull(id)?.let { externalId ->
                externalAuthentication.unregister(externalId)
                externalQuotas.unregister(externalId)
            }
        }
        return previous
    }

    /** Removes both runtime capabilities while retaining persisted account credentials. */
    public fun unregister(providerId: String): ProviderRuntimeConnector? =
        unregisterAll(listOf(providerId)).single()

    /** Typed removal retains the persisted credential records for later reinstallation. */
    public fun unregister(providerId: ProviderId): ProviderRuntimeConnector? =
        unregister(providerId.value)

    /**
     * Describes one installed provider without exposing connector instances or credentials.
     *
     * Returns null when neither capability is registered. A partially installed provider is still
     * described so callers can explain which capability is missing.
     */
    public fun descriptor(providerId: String): ProviderRuntimeDescriptor? {
        val auth = authentication.getById(providerId)
        val quota = quotas.getById(providerId)
        val externalId = ProviderId.parseOrNull(providerId)
        val externalQuota = externalId?.let(externalQuotas::get)
        val externalAuth = externalId?.let(externalAuthentication::get)
        if (auth == null && quota == null && externalQuota == null && externalAuth == null)
            return null
        val metadata =
            auth?.toConnectorMetadata()
                ?: quota?.metadata
                ?: externalAuth?.let {
                    ProviderConnectorMetadata(
                        id = it.providerId.value,
                        displayName = it.displayName,
                        authenticationMethods = emptySet(),
                    )
                }
                ?: externalQuota?.let {
                    ProviderConnectorMetadata(
                        id = it.providerId.value,
                        displayName = it.providerId.value,
                        authenticationMethods = emptySet(),
                    )
                }
                ?: return null
        return ProviderRuntimeDescriptor(metadata, availability(providerId))
    }

    /** Typed descriptor lookup for validated provider identities. */
    public fun descriptor(providerId: ProviderId): ProviderRuntimeDescriptor? =
        descriptor(providerId.value)

    /** Returns descriptors for all registered ids, including incomplete installations. */
    public fun descriptors(): List<ProviderRuntimeDescriptor> =
        (authentication.all().map { it.provider.id } +
                externalAuthentication.all().map { it.providerId.value } +
                quotas.all().map { it.metadata.id } +
                externalQuotas.all().map { it.providerId.value })
            .distinct()
            .sorted()
            .mapNotNull(::descriptor)

    /** Returns complete open-ended provider runtimes. */
    public fun allExternal(): List<ExternalProviderRuntimeConnector> =
        externalAuthentication.all().mapNotNull { auth ->
            externalQuotas.get(auth.providerId)?.let { quota ->
                ExternalProviderRuntimeConnector(auth, quota)
            }
        }

    /** Returns only built-in providers with both operational capabilities currently registered. */
    public fun all(): List<ProviderRuntimeConnector> {
        val quotaById = quotas.all().associateBy { it.metadata.id }
        return authentication.all().mapNotNull { auth ->
            quotaById[auth.provider.id]?.let { quota ->
                ProviderRuntimeConnector(auth, quota.quotaFetcher)
            }
        }
    }
}

/** Keeps the public runtime metadata identical wherever auth-backed metadata is exposed. */
private fun ProviderAuthConnector.toConnectorMetadata(): ProviderConnectorMetadata =
    ProviderConnectorMetadata(
        id = provider.id,
        displayName = provider.displayName,
        authenticationMethods =
            metadata.methods.mapTo(linkedSetOf()) { method ->
                when (method) {
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.BrowserOAuth ->
                        ProviderAuthenticationMethod.BrowserOAuth
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.DeviceCode ->
                        ProviderAuthenticationMethod.DeviceCode
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.ApiKey ->
                        ProviderAuthenticationMethod.ApiKey
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.WebSession ->
                        ProviderAuthenticationMethod.WebSession
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.ManualCookie ->
                        ProviderAuthenticationMethod.ManualCookie
                    dev.sebastiano.headroom.auth.ProviderAuthMethod.WebViewSession ->
                        ProviderAuthenticationMethod.WebViewSession
                }
            },
    )

private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY_REQUESTS = 429

/** From the usage endpoint, unlike the token endpoint, 403 means no access. */
private fun AuthException.toUsageErrorKind(): QuotaErrorKind =
    if (this is AuthException.Rejected && status == HTTP_FORBIDDEN) QuotaErrorKind.Access
    else toQuotaErrorKind()

private fun AuthException.toQuotaErrorKind(): QuotaErrorKind =
    when (this) {
        is AuthException.Network -> QuotaErrorKind.Network
        is AuthException.InvalidResponse -> QuotaErrorKind.Parse
        is AuthException.Rejected ->
            when {
                status == HTTP_TOO_MANY_REQUESTS -> QuotaErrorKind.RateLimited
                requiresSignIn -> QuotaErrorKind.Auth
                else -> QuotaErrorKind.Access
            }
        is AuthException.SignInExpired,
        is AuthException.NotSignedIn,
        is AuthException.SignInFailed,
        is AuthException.TimedOut -> QuotaErrorKind.Auth
    }
