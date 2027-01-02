package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.QuotaSnapshot
import dev.sebastiano.headroom.model.QuotaWindow
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the credits of a Manus account from the documented `usage.availableCredits` endpoint: the
 * spendable total, the monthly quota of the plan, and the daily or weekly refresh credits.
 *
 * Credentials: a Manus API key (sent as `x-manus-api-key`).
 */
public class ManusQuotaFetcher(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
) : QuotaFetcher {
    override val provider: Provider = Provider.Manus

    override suspend fun fetch(credentials: ProviderCredentials): QuotaResult {
        val baseUrl = resolveBaseUrl(credentials.baseUrl, DEFAULT_BASE_URL)
        val request =
            QuotaHttpRequest(
                url = "$baseUrl$CREDITS_PATH",
                headers =
                    mapOf(
                        "x-manus-api-key" to credentials.accessToken,
                        "Accept" to "application/json",
                    ),
            )
        val body =
            when (val outcome = httpClient.fetchBody(request, PROVIDER_NAME)) {
                is HttpOutcome.Ok -> outcome.body
                is HttpOutcome.Failed -> return outcome.failure
            }
        val credits = parseOrNull { quotaJson.parseToJsonElement(body).jsonObject }
        // Only a successful body carries the total: an error body has "ok": false and no credits.
        val total = credits?.doubleOrNull("total_credits") ?: return parseFailure(PROVIDER_NAME)
        return QuotaResult.Success(
            QuotaSnapshot(
                provider = provider,
                accountId = credentials.accountId.orEmpty(),
                planLabel = null,
                windows = listOfNotNull(credits.monthlyWindow(), credits.refreshWindow()),
                fetchedAt = clock.now(),
                balance = QuotaBalance(total, UNIT),
            ),
        )
    }

    private fun JsonObject.monthlyWindow(): QuotaWindow? {
        // The period of a yearly plan ends long after its monthly credits come back, and a lapsed
        // plan's is past. Neither is when this window resets.
        val periodEnd =
            instantOrNull("current_period_end")?.takeIf {
                it - clock.now() in Duration.ZERO..LONGEST_MONTH
            }
        return creditWindow(
            id = "monthly",
            label = "Monthly",
            limit = doubleOrNull("pro_monthly_credits"),
            left = doubleOrNull("periodic_credits"),
            length = THIRTY_DAYS,
            resetsAt = periodEnd,
        )
    }

    private fun JsonObject.refreshWindow(): QuotaWindow? {
        val weekly = stringOrNull("refresh_interval") == "weekly"
        return creditWindow(
            id = if (weekly) "weekly" else "daily",
            label = if (weekly) "Weekly" else "Daily",
            limit = doubleOrNull("max_refresh_credits"),
            left = doubleOrNull("refresh_credits"),
            length = if (weekly) ONE_WEEK else ONE_DAY,
            resetsAt = instantOrNull("next_refresh_time"),
        )
    }

    /** No window without a limit: a free account has neither a monthly quota nor a refresh. */
    private fun creditWindow(
        id: String,
        label: String,
        limit: Double?,
        left: Double?,
        length: Duration,
        resetsAt: Instant?,
    ): QuotaWindow? {
        if (limit == null || limit <= 0 || left == null) return null
        val used = (limit - left).coerceIn(0.0, limit)
        return quotaWindow(
                id = id,
                label = label,
                usedPercent = used / limit * MAX_PERCENT,
                resetsAt = resetsAt,
                length = length,
            )
            .copy(usedAmount = used, limitAmount = limit, amountUnit = UNIT)
    }

    /** Manus sends Unix seconds as text, and "0" for no time. */
    private fun JsonObject.instantOrNull(key: String): Instant? =
        stringOrNull(key)
            ?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?.let {
                parseOrNull { epochSecondsToInstant(it) }
            }

    private companion object {
        const val PROVIDER_NAME = "Manus"
        const val DEFAULT_BASE_URL = "https://api.manus.ai"
        const val CREDITS_PATH = "/v2/usage.availableCredits"
        const val UNIT = "credits"
        val LONGEST_MONTH = 31.days
    }
}
