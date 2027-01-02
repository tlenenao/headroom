package dev.sebastiano.headroom.data.db

import dev.sebastiano.headroom.model.ExternalAccount
import dev.sebastiano.headroom.model.ExternalAccountState
import dev.sebastiano.headroom.model.ExternalQuotaRepository
import dev.sebastiano.headroom.model.ExternalQuotaSnapshot
import dev.sebastiano.headroom.model.HistoryRetention
import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaErrorKind
import dev.sebastiano.headroom.model.UsagePoint
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Stores external provider snapshots in the same accounts/windows/history tables as built-in
 * providers. The provider id stays a string, so no enum expansion or schema migration is needed.
 */
public class RoomExternalQuotaRepository(
    private val dao: QuotaDao,
    scope: CoroutineScope,
    private val clock: () -> Instant = { kotlin.time.Clock.System.now() },
    private val retention: suspend () -> HistoryRetention = { HistoryRetention.LongTerm },
) : ExternalQuotaRepository {
    override val accounts: StateFlow<List<ExternalAccountState>> =
        dao.observeAccounts()
            .map { rows ->
                rows.mapNotNull { row ->
                    val providerId =
                        dev.sebastiano.headroom.model.ProviderId.parseOrNull(row.account.provider)
                            ?: return@mapNotNull null
                    if (Provider.fromId(providerId.value) != null) return@mapNotNull null
                    val account =
                        ExternalAccount(
                            id = row.account.id,
                            providerId = providerId,
                            label = row.account.label,
                            nickname = row.account.nickname,
                            isEnabled = row.account.isEnabled,
                            isDefault = row.account.isDefault,
                        )
                    val snapshot =
                        row.account.fetchedAtEpochMs?.let { fetchedAt ->
                            ExternalQuotaSnapshot(
                                providerId = providerId,
                                accountId = row.account.id,
                                planLabel = row.account.planLabel,
                                windows =
                                    row.windows.sortedBy { it.position }.map { it.toDomain() },
                                fetchedAt = Instant.fromEpochMilliseconds(fetchedAt),
                                balance =
                                    row.account.balanceAmount?.let {
                                        dev.sebastiano.headroom.model.QuotaBalance(
                                            it,
                                            row.account.balanceUnit.orEmpty(),
                                        )
                                    },
                            )
                        }
                    ExternalAccountState(
                        account = account,
                        snapshot = snapshot,
                        lastError = decodeErrorKind(row.account.lastError),
                    )
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override suspend fun storeSnapshot(snapshot: ExternalQuotaSnapshot) {
        require(Provider.fromId(snapshot.providerId.value) == null) {
            "Built-in provider snapshots must use the built-in quota repository"
        }
        val entity = dao.account(snapshot.accountId) ?: return
        require(entity.provider == snapshot.providerId.value) {
            "Snapshot provider does not match the stored account"
        }
        val now = clock()
        val policy = retention()
        dao.storeSnapshot(
            account =
                entity.copy(
                    planLabel = snapshot.planLabel ?: entity.planLabel,
                    fetchedAtEpochMs = snapshot.fetchedAt.toEpochMilliseconds(),
                    lastError = null,
                    balanceAmount = snapshot.balance?.amount,
                    balanceUnit = snapshot.balance?.unit,
                ),
            windows =
                snapshot.windows.mapIndexed { index, window ->
                    window.toEntity(snapshot.accountId, index)
                },
            points =
                snapshot.windows.map { window ->
                    UsagePointEntity(
                        accountId = snapshot.accountId,
                        windowId = window.id,
                        atEpochMs = now.toEpochMilliseconds(),
                        usedPercent = window.usedPercent,
                        resetsAtEpochMs = window.resetsAt?.toEpochMilliseconds(),
                    )
                },
            pruneBeforeEpochMs = now.minus(policy.maxAge).toEpochMilliseconds(),
            resetEvents = ResetEventFinder.None,
        )
    }

    override suspend fun recordFailure(accountId: String, kind: QuotaErrorKind) {
        val entity = dao.account(accountId) ?: return
        if (Provider.fromId(entity.provider) != null) return
        dao.updateError(accountId, kind.name)
    }

    override fun history(accountId: String, windowId: String): Flow<List<UsagePoint>> =
        dao.observeHistory(accountId, windowId).map { points -> points.map { it.toDomain() } }
}
