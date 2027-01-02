package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaBalance
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.QuotaSnapshot
import kotlin.time.Clock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the prepaid API balance of a DeepSeek account. DeepSeek sells no subscription, so there is
 * a balance and no usage window.
 *
 * Credentials: a DeepSeek API key (sent as `Authorization: Bearer`).
 */
public class DeepSeekQuotaFetcher(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
) : QuotaFetcher {
    override val provider: Provider = Provider.DeepSeek

    override suspend fun fetch(credentials: ProviderCredentials): QuotaResult {
        val baseUrl = resolveBaseUrl(credentials.baseUrl, DEFAULT_BASE_URL)
        val request =
            QuotaHttpRequest(
                url = "$baseUrl$BALANCE_PATH",
                headers =
                    mapOf(
                        "Authorization" to bearer(credentials.accessToken),
                        "Accept" to "application/json",
                    ),
            )
        val body =
            when (val outcome = httpClient.fetchBody(request, PROVIDER_NAME)) {
                is HttpOutcome.Ok -> outcome.body
                is HttpOutcome.Failed -> return outcome.failure
            }
        val balance = parseOrNull { parseBalance(body) } ?: return parseFailure(PROVIDER_NAME)
        return QuotaResult.Success(
            QuotaSnapshot(
                provider = provider,
                accountId = credentials.accountId.orEmpty(),
                planLabel = PLAN_LABEL,
                windows = emptyList(),
                fetchedAt = clock.now(),
                balance = balance,
            ),
        )
    }

    /** One balance is shown: a currency that holds money, and dollars when both or neither do. */
    private fun parseBalance(body: String): QuotaBalance? =
        quotaJson
            .parseToJsonElement(body)
            .jsonObject
            .arrayOrNull("balance_infos")
            .orEmpty()
            .mapNotNull { (it as? JsonObject)?.toBalance() }
            .sortedBy { it.unit != DOLLARS }
            .let { balances -> balances.firstOrNull { it.amount > 0 } ?: balances.firstOrNull() }

    private fun JsonObject.toBalance(): QuotaBalance? {
        val currency = stringOrNull("currency") ?: return null
        val amount = stringOrNull("total_balance")?.toDoubleOrNull() ?: return null
        return QuotaBalance(amount, currency)
    }

    private companion object {
        const val PROVIDER_NAME = "DeepSeek"
        const val PLAN_LABEL = "API"
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val BALANCE_PATH = "/user/balance"
        const val DOLLARS = "USD"
    }
}
