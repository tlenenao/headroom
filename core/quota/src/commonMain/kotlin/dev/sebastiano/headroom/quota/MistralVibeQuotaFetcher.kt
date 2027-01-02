package dev.sebastiano.headroom.quota

import dev.sebastiano.headroom.model.Provider
import dev.sebastiano.headroom.model.QuotaResult
import dev.sebastiano.headroom.model.QuotaSnapshot
import dev.sebastiano.headroom.model.QuotaWindow
import kotlin.time.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the included Mistral Vibe Code allowance from the same first-party Billing endpoints used
 * by the official Mistral Vibe client: billing/subscription and billing/budget.
 *
 * This is the Vibe Code allowance, not Mistral Studio API spend. The month is the main allowance;
 * 5-hour and week windows are displayed separately when Billing returns them. Billing may deny
 * budget reads to accounts without the `see_org_inference_usage` permission, which is reported as
 * Access rather than replaced with a guessed limit.
 *
 * Credentials: a Mistral API key (sent as `Authorization: Bearer`).
 */
public class MistralVibeQuotaFetcher(
    private val httpClient: QuotaHttpClient,
    private val clock: Clock = Clock.System,
) : QuotaFetcher {
    override val provider: Provider = Provider.MistralVibe

    override suspend fun fetch(credentials: ProviderCredentials): QuotaResult {
        val baseUrl = resolveBaseUrl(credentials.baseUrl, DEFAULT_BASE_URL)
        val headers =
            mapOf(
                "Authorization" to bearer(credentials.accessToken),
                "Accept" to "application/json",
            )
        fun get(path: String) =
            QuotaHttpRequest(url = "$baseUrl$path", headers = headers, sendOnce = true)
        val plan =
            httpClient.fetchBodyOrNull(get(SUBSCRIPTION_PATH))?.let { body ->
                parseOrNull {
                    quotaJson.parseToJsonElement(body).jsonObject.nonBlankStringOrNull("plan_name")
                }
            }
        val body =
            when (val outcome = httpClient.fetchBody(get(BUDGET_PATH), PROVIDER_NAME)) {
                is HttpOutcome.Ok -> outcome.body
                is HttpOutcome.Failed -> return outcome.failure
            }
        val windows = parseOrNull { parseWindows(body) } ?: return parseFailure(PROVIDER_NAME)
        return QuotaResult.Success(
            QuotaSnapshot(
                provider = provider,
                accountId = credentials.accountId.orEmpty(),
                planLabel = plan,
                windows = windows,
                fetchedAt = clock.now(),
            ),
        )
    }

    /** No windows for a plan without included usage; null when an included budget is incomplete. */
    private fun parseWindows(body: String): List<QuotaWindow>? {
        val budget = quotaJson.parseToJsonElement(body).jsonObject.objectOrNull("vibe_budget")
        return if (budget == null || !budget.hasIncludedAllowance()) {
            emptyList()
        } else {
            budget.toWindows()
        }
    }

    private companion object {
        const val PROVIDER_NAME = "Mistral Vibe"
        const val DEFAULT_BASE_URL = "https://api.mistral.ai/v1"
        const val SUBSCRIPTION_PATH = "/billing/subscription"
        const val BUDGET_PATH = "/billing/budget"
    }
}

private fun JsonObject.hasIncludedAllowance(): Boolean =
    booleanOrNull("included") ?: (doubleOrNull("initial_budget")?.let { it > 0.0 } ?: false)

private fun JsonObject.toWindows(): List<QuotaWindow>? {
    val monthPercent = doubleOrNull("usage_percentage") ?: return null
    val windows = buildList {
        add(
            quotaWindow(
                id = "vibe_month",
                label = "Vibe monthly",
                usedPercent = monthPercent.coerceIn(0.0, 100.0),
                resetsAt = nonBlankStringOrNull("reset_at")?.let(::parseInstantOrNull),
                length = THIRTY_DAYS,
            ),
        )
        (this@toWindows["windows"] as? JsonArray)?.forEach { element ->
            val window = element as? JsonObject ?: return@forEach
            // The month is the budget itself, above.
            val (id, label, length) =
                when (window.nonBlankStringOrNull("name")) {
                    "5h" -> Triple("vibe_5h", "Vibe 5-hour", FIVE_HOURS)
                    "week" -> Triple("vibe_week", "Vibe weekly", ONE_WEEK)
                    else -> return@forEach
                }
            val percent = window.doubleOrNull("usage_percentage") ?: return@forEach
            add(
                quotaWindow(
                        id = id,
                        label = label,
                        usedPercent = percent.coerceIn(0.0, 100.0),
                        resetsAt =
                            window.nonBlankStringOrNull("resets_at")?.let(::parseInstantOrNull),
                        length = length,
                    )
                    .copy(isSecondary = true),
            )
        }
    }
    return windows
}
