package dev.sebastiano.headroom.model

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Persisted quota snapshot for a dynamically registered provider. */
public data class ExternalQuotaSnapshot(
    val providerId: ProviderId,
    val accountId: String,
    val planLabel: String?,
    val windows: List<QuotaWindow>,
    val fetchedAt: Instant,
    val balance: QuotaBalance? = null,
)

/** Current external account metadata, quota and last fetch error. */
public data class ExternalAccountState(
    val account: ExternalAccount,
    val snapshot: ExternalQuotaSnapshot?,
    val lastError: QuotaErrorKind?,
    val isRefreshing: Boolean = false,
)

/** Shared Room-backed quota/history surface for dynamically registered providers. */
public interface ExternalQuotaRepository {
    public val accounts: StateFlow<List<ExternalAccountState>>

    public suspend fun storeSnapshot(snapshot: ExternalQuotaSnapshot)

    public suspend fun recordFailure(accountId: String, kind: QuotaErrorKind)

    public fun history(accountId: String, windowId: String): Flow<List<UsagePoint>>
}
